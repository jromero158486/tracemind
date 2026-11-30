package dev.tracemind.eventpipe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EventPipeClientTest {

    private record Reply(int status, String retryAfter, long delayMs) {
    }

    private final ConcurrentLinkedQueue<Reply> script = new ConcurrentLinkedQueue<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> auth = new CopyOnWriteArrayList<>();
    private final List<Long> times = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private EventPipeClient client;

    private static final EventPipeClient.Options FAST =
            new EventPipeClient.Options(10, Duration.ofSeconds(2), 3, Duration.ofMillis(20), Duration.ofSeconds(5));

    private Dsn start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            times.add(System.nanoTime());
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            auth.add(exchange.getRequestHeaders().getFirst("X-EventPipe-Auth"));
            Reply r = script.poll();
            if (r == null) {
                r = new Reply(200, null, 0);
            }
            try {
                Thread.sleep(r.delayMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (r.retryAfter() != null) {
                exchange.getResponseHeaders().set("Retry-After", r.retryAfter());
            }
            exchange.sendResponseHeaders(r.status(), -1);
            exchange.close();
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        return Dsn.parse("http://k1@127.0.0.1:" + server.getAddress().getPort() + "/7");
    }

    @AfterEach
    void stop() {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    private static Map<String, Object> event() {
        return new EventBuilder(List.of("dev.tracemind.")).exceptionEvent(new IllegalStateException("boom"), "error",
                true, "generic");
    }

    @Test
    void postsTheEventJsonWithTheAuthHeader() throws IOException {
        client = new EventPipeClient(start(), FAST, null);
        String id = client.capture(event());
        assertThat(client.flush(Duration.ofSeconds(5))).isTrue();
        assertThat(client.stats()).containsEntry(EventPipeClient.Outcome.SENT, 1L);
        JsonNode body = JsonMapper.builder().build().readTree(bodies.getFirst());
        assertThat(body.get("event_id").asString()).isEqualTo(id);
        assertThat(body.at("/exception/values/0/type").asString()).isEqualTo("IllegalStateException");
        assertThat(auth.getFirst()).startsWith("EventPipe key=k1,");
    }

    @Test
    void retriesServerErrorsAndStopsOnOtherClientErrors() throws IOException {
        client = new EventPipeClient(start(), FAST, null);
        script.add(new Reply(503, null, 0));
        script.add(new Reply(200, null, 0));
        client.capture(event());
        client.flush(Duration.ofSeconds(5));
        assertThat(bodies).hasSize(2);
        script.add(new Reply(422, null, 0));
        client.capture(event());
        client.flush(Duration.ofSeconds(5));
        assertThat(bodies).hasSize(3);
        assertThat(client.stats()).containsEntry(EventPipeClient.Outcome.SENT, 1L)
                .containsEntry(EventPipeClient.Outcome.RETRIED, 1L)
                .containsEntry(EventPipeClient.Outcome.REJECTED, 1L);
    }

    @Test
    void honoursRetryAfterOn429() throws IOException {
        client = new EventPipeClient(start(), FAST, null);
        script.add(new Reply(429, "1", 0));
        client.capture(event());
        client.flush(Duration.ofSeconds(5));
        assertThat(bodies).hasSize(2);
        assertThat(Duration.ofNanos(times.get(1) - times.get(0))).isGreaterThanOrEqualTo(Duration.ofMillis(950));
        assertThat(client.stats()).containsEntry(EventPipeClient.Outcome.SENT, 1L);
    }

    @Test
    void dropsInsteadOfBlockingWhenTheQueueIsFull() throws IOException {
        EventPipeClient.Options tiny = new EventPipeClient.Options(1, Duration.ofSeconds(2), 1, Duration.ofMillis(10),
                Duration.ofSeconds(1));
        client = new EventPipeClient(start(), tiny, null);
        for (int i = 0; i < 4; i++) {
            script.add(new Reply(200, null, 300));
        }
        long t0 = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            client.capture(event());
        }
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofMillis(200));
        client.flush(Duration.ofSeconds(5));
        assertThat(client.stats().get(EventPipeClient.Outcome.DROPPED)).isGreaterThanOrEqualTo(7L);
    }

    @Test
    void unreachableServerIsCountedAndNeverThrows() throws IOException {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        List<EventPipeClient.Outcome> seen = new CopyOnWriteArrayList<>();
        client = new EventPipeClient(Dsn.parse("http://k@127.0.0.1:" + port + "/1"), FAST, seen::add);
        assertThat(client.capture(event())).isNotNull();
        await().atMost(Duration.ofSeconds(5)).until(() -> seen.contains(EventPipeClient.Outcome.FAILED));
        assertThat(client.stats()).containsEntry(EventPipeClient.Outcome.RETRIED, 2L)
                .containsEntry(EventPipeClient.Outcome.FAILED, 1L);
    }
}
