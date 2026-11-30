package dev.tracemind.common;

import java.util.UUID;
import java.util.regex.Pattern;

/** Request-ID conventions shared by all services. */
public final class RequestIds {

    public static final String HEADER = "X-Request-Id";
    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String MDC_KEY = "request_id";
    public static final String SPAN_TAG = "app.request_id";

    /** Printable, header-safe and short enough to be a span attribute; rejects anything that could inject log/HTTP content. */
    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");

    private RequestIds() {
    }

    public static boolean isValid(String candidate) {
        return candidate != null && VALID.matcher(candidate).matches();
    }

    public static String generate() {
        return UUID.randomUUID().toString();
    }

    /** Returns the incoming ID if valid, otherwise a freshly generated one. */
    public static String acceptOrGenerate(String incoming) {
        return isValid(incoming) ? incoming : generate();
    }
}
