package dev.tracemind.console;

import dev.tracemind.console.Model.SpanView;
import dev.tracemind.console.RequestParams.TimeWindow;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;
import tools.jackson.databind.JsonNode;

/** Jaeger v2 query service, api/v3 (OTLP JSON). Jaeger 2.22 no longer serves the legacy /api/traces search. */
@Component
class JaegerClient {

    static final String NAME = "Jaeger";

    private final RestClient client;
    private final List<String> excludedServices;

    JaegerClient(RestClient.Builder builder, ConsoleProperties properties) {
        this.excludedServices = properties.excludedServices();
        this.client = builder.clone()
                .baseUrl(properties.jaegerUrl().toString())
                .requestFactory(Upstreams.requestFactory(properties.upstreamTimeout()))
                .build();
    }

    List<String> services() {
        JsonNode body = get(uri -> uri.path("/api/v3/services").build(), false);
        List<String> out = new ArrayList<>();
        body.path("services").forEach(s -> out.add(s.asString("")));
        return out;
    }

    List<SpanView> search(String service, TimeWindow window, int limit) {
        return search(service, window, limit, false);
    }

    List<String> knownServices() {
        return services().stream()
                .filter(s -> RequestParams.SERVICE.matcher(s).matches())
                .filter(s -> !excludedServices.contains(s))
                .sorted()
                .toList();
    }

    List<SpanView> search(String service, TimeWindow window, int limit, boolean errorsOnly) {
        JsonNode body = get(uri -> uri.path("/api/v3/traces")
                .queryParam("query.service_name", "{service}")
                .queryParam("query.start_time_min", "{start}")
                .queryParam("query.start_time_max", "{end}")
                .queryParam("query.num_traces", "{limit}")
                .queryParamIfPresent("query.attributes", errorsOnly
                        ? Optional.of("{attributes}") : Optional.empty())
                .build(service, window.start().toString(), window.end().toString(), limit,
                        "{\"error\":\"true\"}"), true);
        return body == null ? List.of() : OtlpTraceParser.parse(body);
    }

    Optional<List<SpanView>> trace(String traceId) {
        JsonNode body = get(uri -> uri.path("/api/v3/traces/{id}").build(traceId), true);
        List<SpanView> spans = body == null ? List.of() : OtlpTraceParser.parse(body);
        return spans.isEmpty() ? Optional.empty() : Optional.of(spans);
    }

    /** 404 means "no traces" for searches and lookups; any other non-2xx is an upstream failure. */
    private JsonNode get(Function<UriBuilder, URI> uri, boolean notFoundIsEmpty) {
        try {
            return client.get().uri(uri).accept(MediaType.APPLICATION_JSON).exchange((request, response) -> {
                int code = response.getStatusCode().value();
                if (code == 404 && notFoundIsEmpty) {
                    return null;
                }
                if (!response.getStatusCode().is2xxSuccessful()) {
                    throw new UpstreamException(NAME, false, NAME + " query API returned HTTP " + code, null);
                }
                return response.bodyTo(JsonNode.class);
            });
        } catch (ResourceAccessException e) {
            throw new UpstreamException(NAME, true, NAME + " query API did not respond", e);
        } catch (RestClientException e) {
            throw new UpstreamException(NAME, false, NAME + " query API returned an unreadable response", e);
        }
    }
}
