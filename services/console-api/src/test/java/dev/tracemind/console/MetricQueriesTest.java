package dev.tracemind.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class MetricQueriesTest {

    private final MetricQueries queries = new MetricQueries("tracemind_traces_span_metrics");
    private final Duration w = Duration.ofSeconds(30);

    @Test
    void requestRateIsServerSpanRatePerService() {
        assertThat(queries.requestRate(List.of("gateway", "checkout"), w)).isEqualTo(
                "sum by (service_name) (rate(tracemind_traces_span_metrics_calls_total"
                        + "{span_kind=\"SPAN_KIND_SERVER\",service_name=~\"gateway|checkout\"}[30s]))");
    }

    @Test
    void errorRatioIsZeroNotAbsentWhenThereAreCallsButNoErrors() {
        String q = queries.errorRatio(List.of(), w);
        assertThat(q).startsWith("(sum by (service_name) (rate(tracemind_traces_span_metrics_calls_total"
                + "{span_kind=\"SPAN_KIND_SERVER\",service_name!=\"\",status_code=\"STATUS_CODE_ERROR\"}[30s]))"
                + " or (sum by (service_name)");
        assertThat(q).contains(" * 0)) / sum by (service_name)");
    }

    @Test
    void quantilesUseServerSpanHistogramBuckets() {
        assertThat(queries.latencyQuantile(0.99, List.of("catalog"), w)).isEqualTo(
                "histogram_quantile(0.99, sum by (service_name, le) (rate("
                        + "tracemind_traces_span_metrics_duration_milliseconds_bucket"
                        + "{span_kind=\"SPAN_KIND_SERVER\",service_name=~\"catalog\"}[30s])))");
    }

    @Test
    void refusesUnvalidatedServiceNames() {
        assertThatThrownBy(() -> queries.requestRate(List.of("gateway\"}or vector(1)"), w))
                .isInstanceOf(InvalidParameterException.class);
    }

    @Test
    void stepTargetsAbout120PointsInWholeScrapeIntervals() {
        Duration scrape = Duration.ofSeconds(5);
        assertThat(MetricQueries.step(Duration.ofMinutes(5), scrape)).isEqualTo(Duration.ofSeconds(5));
        assertThat(MetricQueries.step(Duration.ofMinutes(15), scrape)).isEqualTo(Duration.ofSeconds(10));
        assertThat(MetricQueries.step(Duration.ofHours(1), scrape)).isEqualTo(Duration.ofSeconds(30));
        assertThat(MetricQueries.step(Duration.ofHours(6), scrape)).isEqualTo(Duration.ofSeconds(180));
    }

    @Test
    void rateWindowCoversSeveralScrapesAndTwoSteps() {
        Duration scrape = Duration.ofSeconds(5);
        assertThat(MetricQueries.rateWindow(Duration.ofSeconds(5), scrape)).isEqualTo(Duration.ofSeconds(30));
        assertThat(MetricQueries.rateWindow(Duration.ofSeconds(180), scrape)).isEqualTo(Duration.ofSeconds(360));
    }
}
