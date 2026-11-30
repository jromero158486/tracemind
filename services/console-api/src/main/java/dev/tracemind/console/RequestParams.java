package dev.tracemind.console;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Validates query parameters before calling Jaeger or Prometheus. */
final class RequestParams {

    static final Pattern SERVICE = Pattern.compile("^[a-z0-9][a-z0-9-]{0,39}$");
    static final Pattern SCENARIO = Pattern.compile("^[a-z0-9][a-z0-9-]{0,39}$");
    static final Duration MIN_EPISODE = Duration.ofSeconds(5);
    static final Duration MAX_EPISODE = Duration.ofMinutes(15);
    static final Pattern TRACE_ID = Pattern.compile("^(?:[0-9a-f]{16}|[0-9a-f]{32})$");
    static final Duration DEFAULT_RANGE = Duration.ofMinutes(15);
    static final Duration MIN_RANGE = Duration.ofMinutes(1);
    static final Duration FUTURE_TOLERANCE = Duration.ofMinutes(1);
    static final int MAX_SERVICES = 20;

    private RequestParams() {
    }

    record TimeWindow(Instant start, Instant end) {

        Duration length() {
            return Duration.between(start, end);
        }

        Model.Window json() {
            return new Model.Window(start.toEpochMilli(), end.toEpochMilli());
        }
    }

    static TimeWindow window(Long startMs, Long endMs, Instant now, Duration maxRange) {
        Instant end = endMs == null ? now : Instant.ofEpochMilli(endMs);
        Instant start = startMs == null ? end.minus(DEFAULT_RANGE) : Instant.ofEpochMilli(startMs);
        if (start.toEpochMilli() < 0) {
            throw new InvalidParameterException("start must be a non-negative epoch-millisecond timestamp");
        }
        if (end.isAfter(now.plus(FUTURE_TOLERANCE))) {
            throw new InvalidParameterException("end must not be in the future");
        }
        Duration length = Duration.between(start, end);
        if (length.compareTo(MIN_RANGE) < 0) {
            throw new InvalidParameterException("time range must be at least 1 minute and start must precede end");
        }
        if (length.compareTo(maxRange) > 0) {
            throw new InvalidParameterException("time range must not exceed " + maxRange.toHours() + " hours");
        }
        return new TimeWindow(start, end);
    }

    static List<String> services(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String raw : csv.split(",", -1)) {
            String s = raw.trim();
            if (!SERVICE.matcher(s).matches()) {
                throw new InvalidParameterException("invalid service name");
            }
            if (!out.contains(s)) {
                out.add(s);
            }
        }
        if (out.size() > MAX_SERVICES) {
            throw new InvalidParameterException("at most " + MAX_SERVICES + " services may be selected");
        }
        return List.copyOf(out);
    }

    /** Accepts 16- or 32-hex-digit IDs (case-insensitive) and normalizes to the 32-digit W3C form. */
    static String traceId(String raw) {
        String id = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!TRACE_ID.matcher(id).matches()) {
            throw new InvalidParameterException("trace ID must be 16 or 32 hexadecimal characters");
        }
        return id.length() == 16 ? "0000000000000000" + id : id;
    }

    static int limit(Integer raw, int defaultValue, int max) {
        int value = raw == null ? defaultValue : raw;
        if (value < 1 || value > max) {
            throw new InvalidParameterException("limit must be between 1 and " + max);
        }
        return value;
    }

    static String scenario(String raw) {
        if (raw == null || !SCENARIO.matcher(raw).matches()) {
            throw new InvalidParameterException("scenario must be a lower-case scenario name");
        }
        return raw;
    }

    /** A fault episode as reported by /incidents: 5 s to 15 min long (activations last at most 10 min). */
    static TimeWindow episode(Long startMs, Long endMs, Instant now) {
        if (startMs == null || endMs == null || startMs < 0) {
            throw new InvalidParameterException("start and end of the episode are required");
        }
        Instant start = Instant.ofEpochMilli(startMs);
        Instant end = Instant.ofEpochMilli(endMs);
        if (end.isAfter(now.plus(FUTURE_TOLERANCE))) {
            throw new InvalidParameterException("end must not be in the future");
        }
        Duration length = Duration.between(start, end);
        if (length.compareTo(MIN_EPISODE) < 0 || length.compareTo(MAX_EPISODE) > 0) {
            throw new InvalidParameterException("an episode must last between 5 seconds and 15 minutes");
        }
        return new TimeWindow(start, end);
    }
}
