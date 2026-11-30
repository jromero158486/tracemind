package dev.tracemind.console;

import dev.tracemind.console.Model.SpanView;
import dev.tracemind.console.Model.TraceDetail;
import dev.tracemind.console.Model.TraceSummary;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Groups flat spans into traces and derives per-trace summaries, preserving the span hierarchy via parent IDs. */
final class TraceAssembler {

    private static final Comparator<SpanView> BY_START =
            Comparator.comparingLong(SpanView::startUs).thenComparing(SpanView::spanId);

    private TraceAssembler() {
    }

    /** Groups by trace ID, de-duplicating spans that appear in several per-service search results. */
    static Map<String, List<SpanView>> byTrace(Collection<SpanView> spans) {
        Map<String, Map<String, SpanView>> grouped = new LinkedHashMap<>();
        for (SpanView span : spans) {
            grouped.computeIfAbsent(span.traceId(), k -> new LinkedHashMap<>()).putIfAbsent(span.spanId(), span);
        }
        Map<String, List<SpanView>> out = new LinkedHashMap<>();
        grouped.forEach((id, byId) -> out.put(id, byId.values().stream().sorted(BY_START).toList()));
        return out;
    }

    /** The earliest span whose parent is absent from the trace (normally the gateway server span). */
    static SpanView root(List<SpanView> spans) {
        Map<String, SpanView> byId = index(spans);
        return spans.stream()
                .filter(s -> s.parentSpanId() == null || !byId.containsKey(s.parentSpanId()))
                .min(BY_START)
                .orElseThrow();
    }

    static TraceSummary summarize(List<SpanView> spans) {
        SpanView root = root(spans);
        long start = spans.stream().mapToLong(SpanView::startUs).min().orElse(0);
        long end = spans.stream().mapToLong(SpanView::endUs).max().orElse(0);
        int errors = (int) spans.stream().filter(SpanView::error).count();
        return new TraceSummary(root.traceId(), root.service(), root.name(), start, end - start, spans.size(),
                services(spans), errors, root.httpStatus(), root.requestId());
    }

    static TraceDetail detail(List<SpanView> spans) {
        List<SpanView> sorted = spans.stream().sorted(BY_START).toList();
        Map<String, SpanView> byId = index(sorted);
        List<String> warnings = new ArrayList<>();
        for (SpanView span : sorted) {
            if (span.parentSpanId() == null) {
                continue;
            }
            SpanView parent = byId.get(span.parentSpanId());
            if (parent == null) {
                warnings.add("Span " + span.spanId() + " (" + span.service() + ") references parent "
                        + span.parentSpanId() + ", which is not in the trace (not exported or not yet flushed)");
            } else if (span.startUs() < parent.startUs() || span.endUs() > parent.endUs()) {
                warnings.add("Span " + span.spanId() + " (" + span.service() + ") lies partly outside its parent "
                        + parent.spanId() + " (clock skew between hosts or asynchronous work)");
            }
        }
        long start = sorted.stream().mapToLong(SpanView::startUs).min().orElse(0);
        long end = sorted.stream().mapToLong(SpanView::endUs).max().orElse(0);
        return new TraceDetail(sorted.getFirst().traceId(), start, end - start, services(sorted), sorted, warnings);
    }

    private static List<String> services(List<SpanView> spans) {
        return List.copyOf(spans.stream().sorted(BY_START).map(SpanView::service)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
    }

    private static Map<String, SpanView> index(List<SpanView> spans) {
        return spans.stream().collect(Collectors.toMap(SpanView::spanId, Function.identity(), (a, b) -> a));
    }
}
