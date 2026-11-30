package dev.tracemind.console;

import dev.tracemind.console.Model.ServiceEdge;
import dev.tracemind.console.Model.ServiceNode;
import dev.tracemind.console.Model.SpanView;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Derives the service dependency graph from parent/child span links: an edge A→B exists when a span of service B
 * has its parent span in service A. Latency on an edge is the caller-side (client span) duration when available.
 */
final class TopologyBuilder {

    private TopologyBuilder() {
    }

    record Result(List<ServiceNode> nodes, List<ServiceEdge> edges) {
    }

    private static final class NodeAcc {
        int serverSpans;
        int serverErrors;
        final List<Long> durations = new ArrayList<>();
    }

    private static final class EdgeAcc {
        int calls;
        int errors;
        final List<Long> durations = new ArrayList<>();
    }

    static Result build(Collection<List<SpanView>> traces) {
        Map<String, NodeAcc> nodes = new TreeMap<>();
        Map<String, EdgeAcc> edges = new TreeMap<>();
        for (List<SpanView> trace : traces) {
            Map<String, SpanView> byId = trace.stream()
                    .collect(Collectors.toMap(SpanView::spanId, Function.identity(), (a, b) -> a));
            for (SpanView span : trace) {
                NodeAcc node = nodes.computeIfAbsent(span.service(), k -> new NodeAcc());
                if ("server".equals(span.kind())) {
                    node.serverSpans++;
                    node.durations.add(span.durationUs());
                    if (span.error()) {
                        node.serverErrors++;
                    }
                }
                SpanView parent = span.parentSpanId() == null ? null : byId.get(span.parentSpanId());
                if (parent != null && !parent.service().equals(span.service())) {
                    EdgeAcc edge = edges.computeIfAbsent(parent.service() + "\u0000" + span.service(),
                            k -> new EdgeAcc());
                    edge.calls++;
                    if (span.error() || parent.error()) {
                        edge.errors++;
                    }
                    edge.durations.add("client".equals(parent.kind()) ? parent.durationUs() : span.durationUs());
                }
            }
        }
        List<ServiceNode> nodeList = new ArrayList<>();
        nodes.forEach((service, acc) -> nodeList.add(new ServiceNode(service, acc.serverSpans, acc.serverErrors,
                Percentiles.nearestRankMs(acc.durations, 0.50), Percentiles.nearestRankMs(acc.durations, 0.95))));
        List<ServiceEdge> edgeList = new ArrayList<>();
        edges.forEach((key, acc) -> {
            String[] ends = key.split("\u0000", 2);
            edgeList.add(new ServiceEdge(ends[0], ends[1], acc.calls, acc.errors,
                    Percentiles.nearestRankMs(acc.durations, 0.50), Percentiles.nearestRankMs(acc.durations, 0.95)));
        });
        return new Result(nodeList, edgeList);
    }
}
