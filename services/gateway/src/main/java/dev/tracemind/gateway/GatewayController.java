package dev.tracemind.gateway;

import dev.tracemind.common.Skus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Public edge: validates input before anything is forwarded downstream. */
@RestController
@RequestMapping("/api")
class GatewayController {

    record CheckoutRequest(@NotNull @Pattern(regexp = Skus.PATTERN) String sku,
            @Min(1) @Max(Skus.MAX_QUANTITY) int quantity) {
    }

    private final DownstreamClients downstream;

    GatewayController(DownstreamClients downstream) {
        this.downstream = downstream;
    }

    @GetMapping("/products")
    List<Map<String, Object>> products(@RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        return downstream.products(limit);
    }

    @GetMapping("/products/{sku}")
    Map<String, Object> product(@PathVariable @Pattern(regexp = Skus.PATTERN) String sku) {
        return downstream.product(sku);
    }

    @PostMapping("/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> checkout(@Valid @RequestBody CheckoutRequest request) {
        return downstream.placeOrder(request.sku(), request.quantity());
    }
}
