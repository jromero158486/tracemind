package dev.tracemind.console;

import dev.tracemind.console.Model.SpanView;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Jaeger api/v3 responses captured from the Compose stack. */
final class Fixtures {

    static final String CHECKOUT_TRACE = "dd2a98e1e8cbc86d7dd2904d1eefd870";
    static final String UNKNOWN_SKU_TRACE = "c538ff1792f2e99a396d4600411a5111";
    static final JsonMapper JSON = JsonMapper.builder().build();

    private Fixtures() {
    }

    static String text(String name) {
        try (InputStream in = Fixtures.class.getResourceAsStream("/fixtures/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static JsonNode json(String name) {
        return JSON.readTree(text(name));
    }

    static List<SpanView> checkoutSpans() {
        return OtlpTraceParser.parse(json("jaeger-v3-checkout-trace.json"));
    }

    static List<SpanView> unknownSkuSpans() {
        return OtlpTraceParser.parse(json("jaeger-v3-unknown-sku-trace.json"));
    }

    /** Both traces in one api/v3 search response, as Jaeger returns several traces. */
    static String searchResponse() {
        JsonNode a = json("jaeger-v3-checkout-trace.json");
        JsonNode b = json("jaeger-v3-unknown-sku-trace.json");
        var root = JSON.createObjectNode();
        var array = root.putObject("result").putArray("resourceSpans");
        a.path("result").path("resourceSpans").forEach(array::add);
        b.path("result").path("resourceSpans").forEach(array::add);
        return root.toString();
    }
}
