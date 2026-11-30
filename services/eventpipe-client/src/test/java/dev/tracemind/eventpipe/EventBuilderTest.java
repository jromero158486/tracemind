package dev.tracemind.eventpipe;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EventBuilderTest {

    private final EventBuilder builder = new EventBuilder(List.of("dev.tracemind."));

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> values(Map<String, Object> event) {
        return (List<Map<String, Object>>) ((Map<String, Object>) event.get("exception")).get("values");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> frames(Map<String, Object> value) {
        return (List<Map<String, Object>>) ((Map<String, Object>) value.get("stacktrace")).get("frames");
    }

    private static void price() {
        throw new ArithmeticException("Non-terminating decimal expansion");
    }

    @Test
    void causeChainOldestFirstAndMechanismOnTheThrownException() {
        IllegalStateException thrown;
        try {
            price();
            throw new AssertionError();
        } catch (ArithmeticException e) {
            thrown = new IllegalStateException("pricing failed", e);
        }
        Map<String, Object> event = builder.exceptionEvent(thrown, "error", false, "servlet");
        assertThat(event.get("event_id").toString()).matches("^[0-9a-f]{32}$");
        assertThat(event).containsEntry("platform", "java").containsEntry("level", "error");
        List<Map<String, Object>> values = values(event);
        assertThat(values).extracting(v -> v.get("type")).containsExactly("ArithmeticException",
                "IllegalStateException");
        assertThat(values.get(0)).containsEntry("module", "java.lang")
                .containsEntry("value", "Non-terminating decimal expansion")
                .containsEntry("mechanism", Map.of("type", "chained", "handled", true));
        assertThat(values.get(1)).containsEntry("mechanism", Map.of("type", "servlet", "handled", false));
    }

    @Test
    void framesOldestFirstWithInAppFlag() {
        Map<String, Object> event;
        try {
            price();
            throw new AssertionError();
        } catch (ArithmeticException e) {
            event = builder.exceptionEvent(e, "error", true, "generic");
        }
        List<Map<String, Object>> frames = frames(values(event).get(0));
        Map<String, Object> innermost = frames.getLast();
        assertThat(innermost).containsEntry("module", EventBuilderTest.class.getName())
                .containsEntry("function", "price").containsEntry("in_app", true)
                .containsEntry("filename", "EventBuilderTest.java");
        assertThat((Integer) innermost.get("lineno")).isPositive();
        assertThat(frames.getFirst().get("in_app")).isEqualTo(false);
    }

    @Test
    void cyclicCausesAndLongMessagesAreBounded() {
        RuntimeException a = new RuntimeException("x".repeat(10_000));
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        List<Map<String, Object>> values = values(builder.exceptionEvent(b, "error", true, "generic"));
        assertThat(values).hasSize(2);
        assertThat(values.get(0).get("value").toString()).hasSize(EventBuilder.MAX_TEXT);
    }
}
