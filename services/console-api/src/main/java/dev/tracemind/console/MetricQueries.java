package dev.tracemind.console;

import java.time.Duration;
import java.util.List;

/**
 * The only PromQL the console can run. Each query is a fixed template over the Collector's spanmetrics for SERVER
 * spans; the only variable parts are service names (validated by {@link RequestParams#SERVICE}) and durations.
 */
final class MetricQueries {

    static final int TARGET_POINTS = 120;

    private final String calls;
    private final String buckets;

    MetricQueries(String prefix) {
        this.calls = prefix + "_calls_total";
        this.buckets = prefix + "_duration_milliseconds_bucket";
    }

    private static String selector(List<String> services, String extra) {
        String serviceMatch = services.isEmpty() ? "service_name!=\"\"" : "service_name=~\"" + String.join("|",
                services.stream().peek(MetricQueries::requireValid).toList()) + "\"";
        return "{span_kind=\"SPAN_KIND_SERVER\"," + serviceMatch + extra + "}";
    }

    private static void requireValid(String service) {
        if (!RequestParams.SERVICE.matcher(service).matches()) {
            throw new InvalidParameterException("invalid service name");
        }
    }

    /** Server spans per second, per service. */
    String requestRate(List<String> services, Duration window) {
        return "sum by (service_name) (rate(" + calls + selector(services, "") + "[" + prom(window) + "]))";
    }

    /** Fraction of server spans with status ERROR (0 when there were calls but no errors, absent without calls). */
    String errorRatio(List<String> services, Duration window) {
        String all = "sum by (service_name) (rate(" + calls + selector(services, "") + "[" + prom(window) + "]))";
        String errors = "sum by (service_name) (rate(" + calls
                + selector(services, ",status_code=\"STATUS_CODE_ERROR\"") + "[" + prom(window) + "]))";
        return "(" + errors + " or (" + all + " * 0)) / " + all;
    }

    /** Histogram-estimated latency quantile in milliseconds (linear interpolation inside a bucket). */
    String latencyQuantile(double quantile, List<String> services, Duration window) {
        return "histogram_quantile(" + quantile + ", sum by (service_name, le) (rate(" + buckets
                + selector(services, "") + "[" + prom(window) + "])))";
    }

    /** Ground truth written by the services' FaultRegistry: 1 while a scenario is switched on. */
    static String faultActive() {
        return "max by (scenario, instance) (tracemind_fault_active)";
    }

    /** Server spans (or ERROR server spans) per service over the {@code window} ending at the evaluation time. */
    String phaseCalls(Duration window, boolean errorsOnly) {
        return "sum by (service_name) (increase(" + calls
                + selector(List.of(), errorsOnly ? ",status_code=\"STATUS_CODE_ERROR\"" : "") + "[" + prom(window)
                + "]))";
    }

    /** Histogram-estimated latency quantile over the whole {@code window} ending at the evaluation time. */
    String phaseQuantile(double quantile, Duration window) {
        return "histogram_quantile(" + quantile + ", sum by (service_name, le) (increase(" + buckets
                + selector(List.of(), "") + "[" + prom(window) + "])))";
    }

    /** Resolution: about {@value #TARGET_POINTS} points, rounded up to whole scrape intervals. */
    static Duration step(Duration range, Duration scrapeInterval) {
        long scrape = Math.max(1, scrapeInterval.toSeconds());
        long raw = (long) Math.ceil((double) range.toSeconds() / TARGET_POINTS);
        long intervals = Math.max(1, (long) Math.ceil((double) raw / scrape));
        return Duration.ofSeconds(intervals * scrape);
    }

    /** rate() window: at least six scrapes (so it always spans several samples) and at least two steps. */
    static Duration rateWindow(Duration step, Duration scrapeInterval) {
        Duration minimum = scrapeInterval.multipliedBy(6);
        Duration twoSteps = step.multipliedBy(2);
        return twoSteps.compareTo(minimum) > 0 ? twoSteps : minimum;
    }

    static String prom(Duration d) {
        return d.toMillis() % 1000 == 0 ? d.toSeconds() + "s" : d.toMillis() + "ms";
    }
}
