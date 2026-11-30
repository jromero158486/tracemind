package dev.tracemind.it;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/** Read-only view of one trace as returned by the Jaeger query API ({@code GET /api/traces/{id}}). */
record JaegerTrace(List<Span> spans) {

    record Span(String spanId, String parentSpanId, String service, String operation, String kind,
            Map<String, String> tags) {

        Optional<String> tag(String key) {
            return Optional.ofNullable(tags.get(key));
        }
    }

    static JaegerTrace parse(JsonNode response) {
        JsonNode data = response.path("data");
        if (!data.isArray() || data.isEmpty()) {
            return new JaegerTrace(List.of());
        }
        JsonNode trace = data.get(0);
        Map<String, String> services = new HashMap<>();
        trace.path("processes").properties()
                .forEach(e -> services.put(e.getKey(), e.getValue().path("serviceName").asString()));
        List<Span> spans = new ArrayList<>();
        for (JsonNode span : trace.path("spans")) {
            String parent = null;
            for (JsonNode ref : span.path("references")) {
                if ("CHILD_OF".equals(ref.path("refType").asString())) {
                    parent = ref.path("spanID").asString();
                }
            }
            Map<String, String> tags = new HashMap<>();
            for (JsonNode tag : span.path("tags")) {
                tags.put(tag.path("key").asString(), tag.path("value").asString());
            }
            spans.add(new Span(span.path("spanID").asString(), parent,
                    services.get(span.path("processID").asString()), span.path("operationName").asString(),
                    tags.getOrDefault("span.kind", ""), tags));
        }
        return new JaegerTrace(List.copyOf(spans));
    }

    Set<String> services() {
        return spans.stream().map(Span::service).collect(Collectors.toSet());
    }

    List<Span> spans(String service, String kind) {
        return spans.stream().filter(s -> service.equals(s.service()) && kind.equals(s.kind())).toList();
    }

    Optional<Span> byId(String spanId) {
        return spans.stream().filter(s -> s.spanId().equals(spanId)).findFirst();
    }

    /** Service that owns the parent of {@code span}, i.e. the caller across a process boundary. */
    Optional<String> parentService(Span span) {
        return span.parentSpanId() == null ? Optional.empty() : byId(span.parentSpanId()).map(Span::service);
    }
}
