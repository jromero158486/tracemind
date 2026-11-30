package dev.tracemind.common;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;

/** Access to the current W3C trace ID, e.g. to store it next to business data. */
public final class Traces {

    private static final Pattern TRACE_ID = Pattern.compile("^[0-9a-f]{32}$");

    private Traces() {
    }

    /** The current 32-hex trace ID, or {@code null} when there is no valid current span. */
    public static String currentTraceId(ObjectProvider<Tracer> tracer) {
        Tracer t = tracer.getIfAvailable();
        Span span = t == null ? null : t.currentSpan();
        String id = span == null ? null : span.context().traceId();
        return id != null && TRACE_ID.matcher(id).matches() && !id.chars().allMatch(c -> c == '0') ? id : null;
    }
}
