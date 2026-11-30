package dev.tracemind.eventpipe;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Turns a {@link Throwable} into an eventpipe event (the JSON its server validates in {@code models.py}). Like the
 * Python SDK: the cause chain oldest first (the thrown exception last), frames oldest first, {@code in_app} by package
 * prefix — the server groups by exception types plus in-app {@code module.function}, so line numbers and messages do
 * not split an issue.
 */
public final class EventBuilder {

    public static final String SDK_NAME = "eventpipe.java";
    public static final String SDK_VERSION = "0.1.0";
    static final int MAX_CHAIN = 10;
    static final int MAX_FRAMES = 250;
    static final int MAX_SHORT = 256;
    static final int MAX_PATH = 1024;
    static final int MAX_TEXT = 8192;

    private final List<String> inAppPrefixes;

    public EventBuilder(List<String> inAppPrefixes) {
        this.inAppPrefixes = List.copyOf(inAppPrefixes);
    }

    /** A new event for {@code error}; callers add tags, contexts, request etc. to the returned (mutable) map. */
    public Map<String, Object> exceptionEvent(Throwable error, String level, boolean handled, String mechanism) {
        Map<String, Object> event = base(level);
        List<Map<String, Object>> values = new ArrayList<>();
        for (Throwable t : chain(error)) {
            Map<String, Object> value = new LinkedHashMap<>();
            String name = t.getClass().getName();
            String pkg = t.getClass().getPackageName();
            value.put("type", cut(pkg.isEmpty() ? name : name.substring(pkg.length() + 1), MAX_SHORT));
            value.put("module", pkg.isEmpty() ? null : cut(pkg, MAX_SHORT));
            value.put("value", cut(t.getMessage() == null ? "" : t.getMessage(), MAX_TEXT));
            value.put("stacktrace", Map.of("frames", frames(t)));
            value.put("mechanism", new LinkedHashMap<>(Map.of("type", "chained", "handled", true)));
            values.add(value);
        }
        values.getLast().put("mechanism", Map.of("type", cut(mechanism, MAX_SHORT), "handled", handled));
        event.put("exception", Map.of("values", values));
        return event;
    }

    static List<Throwable> chain(Throwable error) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = error; t != null && seen.add(t) && chain.size() < MAX_CHAIN; t = t.getCause()) {
            chain.add(t);
        }
        Collections.reverse(chain);
        return chain;
    }

    List<Map<String, Object>> frames(Throwable t) {
        StackTraceElement[] stack = t.getStackTrace();
        List<Map<String, Object>> frames = new ArrayList<>();
        // Java lists the innermost frame first; eventpipe (like Python tracebacks) wants it last.
        for (int i = Math.min(stack.length, MAX_FRAMES) - 1; i >= 0; i--) {
            StackTraceElement e = stack[i];
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("filename", e.getFileName() == null ? null : cut(e.getFileName(), MAX_PATH));
            frame.put("module", cut(e.getClassName(), MAX_SHORT));
            frame.put("function", cut(e.getMethodName(), MAX_SHORT));
            frame.put("lineno", e.getLineNumber() >= 0 ? e.getLineNumber() : null);
            frame.put("in_app", isInApp(e.getClassName()));
            frames.add(frame);
        }
        return frames;
    }

    boolean isInApp(String className) {
        return inAppPrefixes.stream().anyMatch(className::startsWith);
    }

    static Map<String, Object> base(String level) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("event_id", UUID.randomUUID().toString().replace("-", ""));
        event.put("timestamp", Instant.now().toString());
        event.put("platform", "java");
        event.put("level", level);
        event.put("sdk", Map.of("name", SDK_NAME, "version", SDK_VERSION));
        Map<String, Object> contexts = new LinkedHashMap<>();
        contexts.put("runtime", Map.of("name", System.getProperty("java.vm.name", "java"), "version",
                System.getProperty("java.version", "")));
        contexts.put("os", Map.of("name", System.getProperty("os.name", "")));
        event.put("contexts", contexts);
        return event;
    }

    static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
