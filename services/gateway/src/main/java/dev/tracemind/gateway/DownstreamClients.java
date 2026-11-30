package dev.tracemind.gateway;

import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Thin pass-through clients; the gateway does not own any domain data. */
@Component
class DownstreamClients {

    private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST_OF_OBJECTS =
            new ParameterizedTypeReference<>() { };
    private static final ParameterizedTypeReference<Map<String, Object>> OBJECT = new ParameterizedTypeReference<>() { };

    private final RestClient catalog;
    private final RestClient checkout;

    DownstreamClients(RestClient.Builder builder,
            @Value("${tracemind.downstream.catalog-url}") String catalogUrl,
            @Value("${tracemind.downstream.checkout-url}") String checkoutUrl) {
        this.catalog = builder.clone().baseUrl(catalogUrl).build();
        this.checkout = builder.clone().baseUrl(checkoutUrl).build();
    }

    List<Map<String, Object>> products(int limit) {
        return catalog.get().uri("/api/products?limit={limit}", limit).retrieve().body(LIST_OF_OBJECTS);
    }

    Map<String, Object> product(String sku) {
        return catalog.get().uri("/api/products/{sku}", sku).retrieve().body(OBJECT);
    }

    Map<String, Object> placeOrder(String sku, int quantity) {
        return checkout.post()
                .uri("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("sku", sku, "quantity", quantity))
                .retrieve()
                .body(OBJECT);
    }

    Map<String, Object> faults(String service) {
        return client(service).get().uri("/internal/faults").retrieve().body(OBJECT);
    }

    Map<String, Object> activateFault(String service, String scenario, long durationSeconds) {
        return client(service).put()
                .uri("/internal/faults/{scenario}", scenario)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("durationSeconds", durationSeconds))
                .retrieve()
                .body(OBJECT);
    }

    void deactivateFault(String service, String scenario) {
        client(service).delete().uri("/internal/faults/{scenario}", scenario).retrieve().toBodilessEntity();
    }

    private RestClient client(String service) {
        return switch (service) {
            case "catalog" -> catalog;
            case "checkout" -> checkout;
            default -> throw new IllegalArgumentException("Unknown service " + service);
        };
    }
}
