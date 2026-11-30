package dev.tracemind.eventpipe;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends events on a background thread. A full queue drops and counts the event.
 * Network errors and 5xx are retried with backoff; 429 uses Retry-After; other 4xx are rejected.
 */
public final class EventPipeClient implements AutoCloseable {

    public enum Outcome { SENT, RETRIED, REJECTED, FAILED, DROPPED }

    public record Options(int queueCapacity, Duration timeout, int maxAttempts, Duration backoff,
            Duration maxRetryAfter) {
        public static Options defaults() {
            return new Options(200, Duration.ofSeconds(3), 3, Duration.ofMillis(200), Duration.ofSeconds(30));
        }
    }

    private final Dsn dsn;
    private final Options options;
    private final HttpClient http;
    private final ObjectMapper json = JsonMapper.builder().build();
    private final BlockingQueue<Map<String, Object>> queue;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final Map<Outcome, LongAdder> stats = new EnumMap<>(Outcome.class);
    private final Consumer<Outcome> listener;
    private final Thread worker;
    private volatile boolean closed;

    public EventPipeClient(Dsn dsn, Options options, Consumer<Outcome> listener) {
        this.dsn = dsn;
        this.options = options;
        this.listener = listener == null ? o -> { } : listener;
        this.queue = new ArrayBlockingQueue<>(options.queueCapacity());
        this.http = HttpClient.newBuilder().connectTimeout(options.timeout()).build();
        for (Outcome o : Outcome.values()) {
            stats.put(o, new LongAdder());
        }
        this.worker = Thread.ofPlatform().daemon().name("eventpipe-sender").start(this::run);
    }

    /** Queues the event; returns its {@code event_id}, or {@code null} if it was dropped. */
    public String capture(Map<String, Object> event) {
        try {
            if (closed || !queue.offer(event)) {
                count(Outcome.DROPPED);
                return null;
            }
            return String.valueOf(event.get("event_id"));
        } catch (RuntimeException e) {
            count(Outcome.DROPPED);
            return null;
        }
    }

    /** Waits until everything queued so far was delivered or given up on. */
    public boolean flush(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!queue.isEmpty() || inFlight.get() > 0) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    public Map<Outcome, Long> stats() {
        Map<Outcome, Long> out = new EnumMap<>(Outcome.class);
        stats.forEach((k, v) -> out.put(k, v.sum()));
        return out;
    }

    @Override
    public void close() {
        flush(Duration.ofSeconds(2));
        closed = true;
        worker.interrupt();
    }

    private void run() {
        while (!closed) {
            Map<String, Object> event;
            try {
                event = queue.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (event == null) {
                continue;
            }
            inFlight.incrementAndGet();
            try {
                deliver(event);
            } catch (RuntimeException e) {
                count(Outcome.FAILED);
            } finally {
                inFlight.decrementAndGet();
            }
        }
    }

    private void deliver(Map<String, Object> event) {
        HttpRequest request = HttpRequest.newBuilder(dsn.ingestUrl())
                .timeout(options.timeout())
                .header("Content-Type", "application/json")
                .header("X-EventPipe-Auth", dsn.authHeader())
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(event)))
                .build();
        for (int attempt = 1; attempt <= options.maxAttempts(); attempt++) {
            Duration wait;
            try {
                HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
                int code = response.statusCode();
                if (code >= 200 && code < 300) {
                    count(Outcome.SENT);
                    return;
                }
                if (code == 429) {
                    wait = retryAfter(response.headers().firstValue("Retry-After").orElse(null));
                } else if (code >= 500) {
                    wait = backoff(attempt);
                } else {
                    count(Outcome.REJECTED);
                    return;
                }
            } catch (IOException e) {
                wait = backoff(attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                count(Outcome.FAILED);
                return;
            }
            if (attempt == options.maxAttempts()) {
                break;
            }
            count(Outcome.RETRIED);
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                count(Outcome.FAILED);
                return;
            }
        }
        count(Outcome.FAILED);
    }

    Duration backoff(int attempt) {
        long base = options.backoff().toMillis() << (attempt - 1);
        return Duration.ofMillis(base + ThreadLocalRandom.current().nextLong(options.backoff().toMillis() + 1));
    }

    Duration retryAfter(String header) {
        long seconds = 1;
        if (header != null && header.strip().matches("\\d{1,6}")) {
            seconds = Math.max(1, Long.parseLong(header.strip()));
        }
        Duration wait = Duration.ofSeconds(seconds);
        return wait.compareTo(options.maxRetryAfter()) > 0 ? options.maxRetryAfter() : wait;
    }

    private void count(Outcome outcome) {
        stats.get(outcome).increment();
        try {
            listener.accept(outcome);
        } catch (RuntimeException ignored) {
            // metrics must never break delivery
        }
    }
}
