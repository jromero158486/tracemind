package dev.tracemind.console;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.console.Model.ServiceEdge;
import dev.tracemind.console.Model.ServiceNode;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class TopologyBuilderTest {

    @Test
    void derivesEdgesFromCrossServiceParentLinks() {
        TopologyBuilder.Result result = TopologyBuilder.build(List.of(Fixtures.checkoutSpans()));
        Map<String, ServiceEdge> edges = result.edges().stream()
                .collect(Collectors.toMap(e -> e.source() + "->" + e.target(), Function.identity()));
        assertThat(edges).containsOnlyKeys("gateway->checkout", "checkout->catalog");
        assertThat(edges.get("gateway->checkout").calls()).isEqualTo(1);
        assertThat(edges.get("checkout->catalog").calls()).isEqualTo(2); // product lookup + reservation
        assertThat(result.edges()).allSatisfy(e -> {
            assertThat(e.errors()).isZero();
            assertThat(e.p50Ms()).isPositive();
            assertThat(e.p95Ms()).isGreaterThanOrEqualTo(e.p50Ms());
        });
    }

    @Test
    void countsErrorsOnEdgesAndServerSpansPerNode() {
        TopologyBuilder.Result result = TopologyBuilder.build(
                List.of(Fixtures.checkoutSpans(), Fixtures.unknownSkuSpans()));
        Map<String, ServiceEdge> edges = result.edges().stream()
                .collect(Collectors.toMap(e -> e.source() + "->" + e.target(), Function.identity()));
        assertThat(edges.get("gateway->checkout").calls()).isEqualTo(2);
        assertThat(edges.get("gateway->checkout").errors()).isEqualTo(1);
        assertThat(edges.get("checkout->catalog").calls()).isEqualTo(3);
        assertThat(edges.get("checkout->catalog").errors()).isEqualTo(1);

        Map<String, ServiceNode> nodes = result.nodes().stream()
                .collect(Collectors.toMap(ServiceNode::service, Function.identity()));
        assertThat(nodes).containsOnlyKeys("gateway", "checkout", "catalog");
        assertThat(nodes.get("catalog").serverSpans()).isEqualTo(3);
        // A 404 is a client error, not a server fault: server spans stay non-error (OTel HTTP semantic conventions).
        assertThat(nodes.values()).allSatisfy(n -> assertThat(n.serverErrors()).isZero());
    }

    @Test
    void emptyInputGivesEmptyGraph() {
        TopologyBuilder.Result result = TopologyBuilder.build(List.of());
        assertThat(result.nodes()).isEmpty();
        assertThat(result.edges()).isEmpty();
    }

    @Test
    void nearestRankPercentiles() {
        List<Long> micros = List.of(1_000L, 2_000L, 3_000L, 4_000L, 100_000L);
        assertThat(Percentiles.nearestRankMs(micros, 0.5)).isEqualTo(3.0);
        assertThat(Percentiles.nearestRankMs(micros, 0.95)).isEqualTo(100.0);
        assertThat(Percentiles.nearestRankMs(List.of(), 0.5)).isNull();
    }
}
