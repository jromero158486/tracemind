package dev.tracemind.console;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.console.Model.SpanView;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class OtlpTraceParserTest {

    @Test
    void parsesServicesKindsParentsAndRequestIds() {
        List<SpanView> spans = Fixtures.checkoutSpans();
        Map<String, SpanView> byId = spans.stream().collect(Collectors.toMap(SpanView::spanId, Function.identity()));

        assertThat(spans).allSatisfy(s -> assertThat(s.traceId()).isEqualTo(Fixtures.CHECKOUT_TRACE));
        assertThat(spans).extracting(SpanView::service).containsOnly("gateway", "checkout", "catalog");
        assertThat(spans).filteredOn(s -> s.parentSpanId() == null).singleElement()
                .satisfies(root -> {
                    assertThat(root.service()).isEqualTo("gateway");
                    assertThat(root.kind()).isEqualTo("server");
                    assertThat(root.httpStatus()).isEqualTo(201);
                });
        assertThat(spans).filteredOn(s -> s.kind().equals("server"))
                .allSatisfy(s -> assertThat(s.requestId()).isEqualTo("demo-m1-20261102-checkout"));
        // Every catalog server span is called by a checkout client span.
        assertThat(spans).filteredOn(s -> s.service().equals("catalog")).allSatisfy(s -> {
            SpanView parent = byId.get(s.parentSpanId());
            assertThat(parent.service()).isEqualTo("checkout");
            assertThat(parent.kind()).isEqualTo("client");
        });
        assertThat(spans).noneMatch(SpanView::error);
        assertThat(spans).allSatisfy(s -> assertThat(s.durationUs()).isPositive());
    }

    @Test
    void marksErrorStatusAndKeepsMessage() {
        List<SpanView> errors = Fixtures.unknownSkuSpans().stream().filter(SpanView::error).toList();
        assertThat(errors).isNotEmpty().allSatisfy(s -> {
            assertThat(s.kind()).isEqualTo("client");
            assertThat(s.statusMessage()).contains("404");
        });
    }

    @Test
    void mapsNumericAndNamedSpanKinds() {
        assertThat(OtlpTraceParser.kind(Fixtures.JSON.readTree("2"))).isEqualTo("server");
        assertThat(OtlpTraceParser.kind(Fixtures.JSON.readTree("\"SPAN_KIND_CLIENT\""))).isEqualTo("client");
        assertThat(OtlpTraceParser.kind(Fixtures.JSON.readTree("9"))).isEqualTo("unspecified");
    }

    @Test
    void emptyOrForeignPayloadYieldsNoSpans() {
        assertThat(OtlpTraceParser.parse(Fixtures.JSON.readTree("{}"))).isEmpty();
        assertThat(OtlpTraceParser.parse(Fixtures.JSON.readTree("{\"result\":{\"resourceSpans\":[]}}"))).isEmpty();
    }
}
