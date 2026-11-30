package dev.tracemind.console;

import dev.tracemind.console.Model.SpanView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;

/** Flattens Jaeger's api/v3 (OTLP JSON) responses into one {@link SpanView} per span. */
final class OtlpTraceParser {

    private static final int STATUS_ERROR = 2;

    private OtlpTraceParser() {
    }

    static List<SpanView> parse(JsonNode root) {
        List<SpanView> out = new ArrayList<>();
        for (JsonNode resourceSpans : root.path("result").path("resourceSpans")) {
            String service = attributes(resourceSpans.path("resource").path("attributes"))
                    .getOrDefault("service.name", "unknown");
            for (JsonNode scopeSpans : resourceSpans.path("scopeSpans")) {
                for (JsonNode span : scopeSpans.path("spans")) {
                    out.add(span(service, span));
                }
            }
        }
        return out;
    }

    private static SpanView span(String service, JsonNode s) {
        long startNs = parseLong(s.path("startTimeUnixNano"));
        long endNs = parseLong(s.path("endTimeUnixNano"));
        Map<String, String> attributes = attributes(s.path("attributes"));
        JsonNode status = s.path("status");
        boolean error = status.path("code").asInt(0) == STATUS_ERROR
                || "STATUS_CODE_ERROR".equals(status.path("code").asString(""));
        String parent = s.path("parentSpanId").asString("");
        String message = status.path("message").asString("");
        return new SpanView(
                s.path("traceId").asString(""),
                s.path("spanId").asString(""),
                parent.isEmpty() ? null : parent,
                service,
                s.path("name").asString(""),
                kind(s.path("kind")),
                startNs / 1_000,
                Math.max(0, endNs - startNs) / 1_000,
                error,
                message.isEmpty() ? null : message,
                httpStatus(attributes),
                attributes.get("app.request_id"),
                attributes);
    }

    static String kind(JsonNode node) {
        String text = node.asString("");
        int code = node.isNumber() ? node.asInt() : switch (text) {
            case "SPAN_KIND_INTERNAL" -> 1;
            case "SPAN_KIND_SERVER" -> 2;
            case "SPAN_KIND_CLIENT" -> 3;
            case "SPAN_KIND_PRODUCER" -> 4;
            case "SPAN_KIND_CONSUMER" -> 5;
            default -> 0;
        };
        return switch (code) {
            case 1 -> "internal";
            case 2 -> "server";
            case 3 -> "client";
            case 4 -> "producer";
            case 5 -> "consumer";
            default -> "unspecified";
        };
    }

    private static Integer httpStatus(Map<String, String> attributes) {
        String value = attributes.getOrDefault("http.response.status_code", attributes.get("status"));
        if (value != null && value.matches("^[1-5]\\d\\d$")) {
            return Integer.valueOf(value);
        }
        return null;
    }

    private static Map<String, String> attributes(JsonNode list) {
        Map<String, String> out = new TreeMap<>();
        for (JsonNode attribute : list) {
            JsonNode value = attribute.path("value");
            String text;
            if (value.has("stringValue")) {
                text = value.path("stringValue").asString("");
            } else if (value.has("intValue")) {
                text = value.path("intValue").asString("");
            } else if (value.has("boolValue")) {
                text = String.valueOf(value.path("boolValue").asBoolean());
            } else if (value.has("doubleValue")) {
                text = value.path("doubleValue").asString("");
            } else {
                text = value.toString();
            }
            out.put(attribute.path("key").asString(""), text);
        }
        return out;
    }

    private static long parseLong(JsonNode node) {
        try {
            return Long.parseLong(node.asString("0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
