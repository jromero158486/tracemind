package dev.tracemind.console;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.console.Model.SpanView;
import dev.tracemind.console.Model.TraceDetail;
import dev.tracemind.console.Model.TraceSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TraceAssemblerTest {

    @Test
    void groupsAndDeduplicatesSpansFromOverlappingSearches() {
        List<SpanView> all = new ArrayList<>(Fixtures.checkoutSpans());
        all.addAll(Fixtures.checkoutSpans());
        all.addAll(Fixtures.unknownSkuSpans());
        Map<String, List<SpanView>> traces = TraceAssembler.byTrace(all);
        assertThat(traces).containsOnlyKeys(Fixtures.CHECKOUT_TRACE, Fixtures.UNKNOWN_SKU_TRACE);
        assertThat(traces.get(Fixtures.CHECKOUT_TRACE)).hasSameSizeAs(Fixtures.checkoutSpans());
        assertThat(traces.get(Fixtures.CHECKOUT_TRACE)).isSortedAccordingTo(
                (a, b) -> Long.compare(a.startUs(), b.startUs()));
    }

    @Test
    void summaryUsesRootSpanAndWallClockExtent() {
        List<SpanView> spans = Fixtures.checkoutSpans();
        TraceSummary summary = TraceAssembler.summarize(spans);
        SpanView root = TraceAssembler.root(spans);
        assertThat(summary.rootService()).isEqualTo("gateway");
        assertThat(summary.rootName()).isEqualTo("http post /api/checkout");
        assertThat(summary.services()).containsExactly("gateway", "checkout", "catalog");
        assertThat(summary.durationUs()).isEqualTo(root.durationUs());
        assertThat(summary.errorCount()).isZero();
        assertThat(summary.httpStatus()).isEqualTo(201);
        assertThat(summary.requestId()).isEqualTo("demo-m1-20261102-checkout");

        TraceSummary failed = TraceAssembler.summarize(Fixtures.unknownSkuSpans());
        assertThat(failed.httpStatus()).isEqualTo(404);
        assertThat(failed.errorCount()).isPositive();
    }

    @Test
    void detailHasNoWarningsForAWellFormedTrace() {
        TraceDetail detail = TraceAssembler.detail(Fixtures.checkoutSpans());
        assertThat(detail.warnings()).isEmpty();
        assertThat(detail.spans().getFirst().parentSpanId()).isNull();
    }

    @Test
    void detailWarnsAboutMissingParentsAndSkew() {
        List<SpanView> spans = new ArrayList<>(Fixtures.checkoutSpans());
        SpanView root = TraceAssembler.root(spans);
        SpanView child = spans.stream().filter(s -> root.spanId().equals(s.parentSpanId())).findFirst().orElseThrow();
        spans.remove(child);
        spans.add(new SpanView(child.traceId(), child.spanId(), child.parentSpanId(), child.service(), child.name(),
                child.kind(), child.startUs(), root.durationUs() * 2, false, null, null, null, Map.of()));
        spans.add(new SpanView(root.traceId(), "ffffffffffffffff", "0123456789abcdef", "catalog", "orphan",
                "server", root.startUs() + 1, 1, false, null, null, null, Map.of()));
        List<String> warnings = TraceAssembler.detail(spans).warnings();
        assertThat(warnings).anyMatch(w -> w.contains("ffffffffffffffff") && w.contains("not in the trace"));
        assertThat(warnings).anyMatch(w -> w.contains(child.spanId()) && w.contains("outside its parent"));
    }
}
