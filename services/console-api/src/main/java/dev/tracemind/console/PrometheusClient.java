package dev.tracemind.console;

import dev.tracemind.console.Model.Point;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/** Prometheus HTTP API. Queries are POSTed as form data so PromQL never has to be hand-encoded into a URL. */
@Component
class PrometheusClient {

    static final String NAME = "Prometheus";

    private final RestClient client;

    PrometheusClient(RestClient.Builder builder, ConsoleProperties properties) {
        this.client = builder.clone()
                .baseUrl(properties.prometheusUrl().toString())
                .requestFactory(Upstreams.requestFactory(properties.upstreamTimeout()))
                .build();
    }

    /** Range query; one series per {@code service_name}. NaN/Inf samples (e.g. no traffic) become null. */
    Map<String, List<Point>> queryRange(String query, Instant start, Instant end, Duration step) {
        Map<String, List<Point>> out = new TreeMap<>();
        for (Map.Entry<JsonNode, List<Point>> series : queryRangeSeries(query, start, end, step)) {
            out.put(series.getKey().path("service_name").asString(""), series.getValue());
        }
        return out;
    }

    /** Range query returning (label set, points) pairs. */
    List<Map.Entry<JsonNode, List<Point>>> queryRangeSeries(String query, Instant start, Instant end, Duration step) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("query", query);
        form.add("start", seconds(start));
        form.add("end", seconds(end));
        form.add("step", step.toSeconds() + "s");
        JsonNode data = post("/api/v1/query_range", form);
        List<Map.Entry<JsonNode, List<Point>>> out = new ArrayList<>();
        for (JsonNode series : data.path("result")) {
            List<Point> points = new ArrayList<>();
            for (JsonNode value : series.path("values")) {
                points.add(new Point(Math.round(value.get(0).asDouble() * 1000), finite(value.get(1).asString(""))));
            }
            out.add(Map.entry(series.path("metric"), points));
        }
        return out;
    }

    /** Instant query returning (label set, value) pairs. */
    List<Map.Entry<JsonNode, Double>> query(String query) {
        return query(query, null);
    }

    /** Instant query evaluated at {@code time} (now when null). */
    List<Map.Entry<JsonNode, Double>> query(String query, Instant time) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("query", query);
        if (time != null) {
            form.add("time", seconds(time));
        }
        JsonNode data = post("/api/v1/query", form);
        List<Map.Entry<JsonNode, Double>> out = new ArrayList<>();
        for (JsonNode sample : data.path("result")) {
            out.add(new SimpleImmutableEntry<>(sample.path("metric"),
                    finite(sample.path("value").get(1).asString(""))));
        }
        return out;
    }

    private JsonNode post(String path, MultiValueMap<String, String> form) {
        JsonNode body;
        try {
            body = client.post().uri(path)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .exchange((request, response) -> {
                        if (!response.getStatusCode().is2xxSuccessful()) {
                            throw new UpstreamException(NAME, false,
                                    NAME + " returned HTTP " + response.getStatusCode().value(), null);
                        }
                        return response.bodyTo(JsonNode.class);
                    });
        } catch (ResourceAccessException e) {
            throw new UpstreamException(NAME, true, NAME + " did not respond", e);
        } catch (RestClientException e) {
            throw new UpstreamException(NAME, false, NAME + " returned an unreadable response", e);
        }
        if (body == null || !"success".equals(body.path("status").asString(""))) {
            throw new UpstreamException(NAME, false, NAME + " rejected the query", null);
        }
        return body.path("data");
    }

    static String seconds(Instant instant) {
        return BigDecimal.valueOf(instant.toEpochMilli(), 3).toPlainString();
    }

    static Double finite(String text) {
        try {
            double v = Double.parseDouble(text);
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
