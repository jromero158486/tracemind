package dev.tracemind.common.faults;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Failure scenarios a service can switch on for a bounded time. Disabled unless the service runs with
 * {@code tracemind.faults.enabled=true}; every activation expires on its own and is kept in a short history, and the
 * {@code tracemind.fault.active} gauge exports the ground-truth window to Prometheus.
 */
public class FaultRegistry {

    public static final Duration MIN_DURATION = Duration.ofSeconds(5);
    public static final Duration MAX_DURATION = Duration.ofMinutes(10);
    public static final String SPAN_ATTRIBUTE = "app.fault.scenario";
    static final int HISTORY_LIMIT = 100;

    public record Scenario(String name, String description) {
    }

    public record Activation(String scenario, Instant startedAt, Instant expiresAt, Instant endedAt, String endReason) {
    }

    public record ScenarioState(String scenario, String description, boolean active, Instant startedAt,
            Instant expiresAt) {
    }

    public static class FaultInjectionDisabledException extends RuntimeException {
        FaultInjectionDisabledException() {
            super("Fault injection is disabled");
        }
    }

    public static class UnknownScenarioException extends RuntimeException {
        UnknownScenarioException(String scenario) {
            super("Unknown scenario: " + scenario);
        }
    }

    private final Map<String, String> scenarios;
    private final boolean enabled;
    private final Clock clock;
    private final ObjectProvider<Tracer> tracer;
    private final Map<String, Activation> active = new ConcurrentHashMap<>();
    private final Deque<Activation> history = new ArrayDeque<>();
    private final Map<String, Counter> applied = new LinkedHashMap<>();

    public FaultRegistry(List<Scenario> scenarios, boolean enabled, Clock clock, MeterRegistry meters,
            ObjectProvider<Tracer> tracer) {
        Map<String, String> byName = new LinkedHashMap<>();
        scenarios.forEach(s -> byName.put(s.name(), s.description()));
        this.scenarios = Collections.unmodifiableMap(byName);
        this.enabled = enabled;
        this.clock = clock;
        this.tracer = tracer;
        for (String name : this.scenarios.keySet()) {
            Gauge.builder("tracemind.fault.active", () -> isActive(name) ? 1 : 0)
                    .description("1 while the failure scenario is switched on (ground truth)")
                    .tag("scenario", name)
                    .register(meters);
            applied.put(name, Counter.builder("tracemind.fault.applied")
                    .description("Requests whose handling was changed by an active failure scenario")
                    .tag("scenario", name)
                    .register(meters));
        }
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean isActive(String scenario) {
        Activation current = active.get(scenario);
        if (current == null) {
            return false;
        }
        if (!clock.instant().isBefore(current.expiresAt())) {
            end(scenario, current, current.expiresAt(), "expired");
            return false;
        }
        return true;
    }

    /** Records that the scenario changed this request: counter + attribute on the current span. */
    public void markApplied(String scenario) {
        Counter counter = applied.get(scenario);
        if (counter != null) {
            counter.increment();
        }
        Tracer t = tracer.getIfAvailable();
        Span span = t == null ? null : t.currentSpan();
        if (span != null) {
            span.tag(SPAN_ATTRIBUTE, scenario);
        }
    }

    public boolean applyIfActive(String scenario) {
        if (!isActive(scenario)) {
            return false;
        }
        markApplied(scenario);
        return true;
    }

    public synchronized ScenarioState activate(String scenario, Duration duration) {
        requireUsable(scenario);
        if (duration.compareTo(MIN_DURATION) < 0 || duration.compareTo(MAX_DURATION) > 0) {
            throw new IllegalArgumentException("Duration must be between " + MIN_DURATION.toSeconds() + " and "
                    + MAX_DURATION.toSeconds() + " seconds");
        }
        Instant now = clock.instant();
        Activation previous = active.get(scenario);
        if (previous != null) {
            end(scenario, previous, now, "replaced");
        }
        active.put(scenario, new Activation(scenario, now, now.plus(duration), null, null));
        return state(scenario);
    }

    /** @return true if the scenario was active */
    public synchronized boolean deactivate(String scenario) {
        requireUsable(scenario);
        Activation current = active.get(scenario);
        if (current == null || !isActive(scenario)) {
            return false;
        }
        end(scenario, current, clock.instant(), "deactivated");
        return true;
    }

    public List<ScenarioState> states() {
        return scenarios.keySet().stream().map(this::state).toList();
    }

    /** Ended and running activations, newest first. */
    public synchronized List<Activation> history() {
        List<Activation> result = new ArrayList<>();
        states();
        active.values().stream()
                .sorted((a, b) -> b.startedAt().compareTo(a.startedAt()))
                .forEach(result::add);
        result.addAll(history);
        return result;
    }

    private ScenarioState state(String scenario) {
        boolean on = isActive(scenario);
        Activation current = on ? active.get(scenario) : null;
        return new ScenarioState(scenario, scenarios.get(scenario), current != null,
                current == null ? null : current.startedAt(), current == null ? null : current.expiresAt());
    }

    private void requireUsable(String scenario) {
        if (!enabled) {
            throw new FaultInjectionDisabledException();
        }
        if (!scenarios.containsKey(scenario)) {
            throw new UnknownScenarioException(scenario);
        }
    }

    private synchronized void end(String scenario, Activation activation, Instant endedAt, String reason) {
        if (!active.remove(scenario, activation)) {
            return;
        }
        history.addFirst(new Activation(scenario, activation.startedAt(), activation.expiresAt(), endedAt, reason));
        while (history.size() > HISTORY_LIMIT) {
            history.removeLast();
        }
    }
}
