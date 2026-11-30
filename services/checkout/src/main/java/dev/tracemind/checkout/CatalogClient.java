package dev.tracemind.checkout;

import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Calls the catalog service. The auto-configured builder adds trace-context and request-ID propagation. */
@Component
class CatalogClient {

    record ProductView(String sku, String name, long priceCents, int stock) {
    }

    record ReservationView(String sku, int reserved, int remainingStock) {
    }

    private final RestClient client;

    CatalogClient(RestClient.Builder builder, @Value("${tracemind.downstream.catalog-url}") String baseUrl) {
        this.client = builder.baseUrl(baseUrl).build();
    }

    ProductView product(String sku) {
        return client.get().uri("/api/products/{sku}", sku).retrieve().body(ProductView.class);
    }

    ReservationView reserve(String sku, int quantity) {
        return client.post()
                .uri("/api/products/{sku}/reservations", sku)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("quantity", quantity))
                .retrieve()
                .body(ReservationView.class);
    }
}
