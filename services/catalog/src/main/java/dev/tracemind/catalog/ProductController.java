package dev.tracemind.catalog;

import dev.tracemind.common.Skus;
import dev.tracemind.common.Traces;
import dev.tracemind.common.faults.FaultRegistry;
import io.micrometer.tracing.Tracer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/products")
class ProductController {

    record ReservationRequest(@Min(1) @Max(Skus.MAX_QUANTITY) int quantity) {
    }

    record ReservationResponse(String sku, int reserved, int remainingStock) {
    }

    static final int MAX_PAGE = 200;

    private final ProductRepository repository;
    private final FaultRegistry faults;
    private final Duration timeoutDelay;
    private final Duration poolHold;
    private final ObjectProvider<Tracer> tracer;

    ProductController(ProductRepository repository, FaultRegistry faults,
            @Value("${tracemind.faults.timeout-delay}") Duration timeoutDelay,
            @Value("${tracemind.faults.pool-hold}") Duration poolHold, ObjectProvider<Tracer> tracer) {
        this.repository = repository;
        this.faults = faults;
        this.timeoutDelay = timeoutDelay;
        this.poolHold = poolHold;
        this.tracer = tracer;
    }

    @GetMapping
    List<Product> list(@RequestParam(defaultValue = "50") @Min(1) @Max(MAX_PAGE) int limit) {
        return repository.page(limit, faults.applyIfActive(CatalogFaults.N_PLUS_ONE));
    }

    @GetMapping("/{sku}")
    Product get(@PathVariable @Pattern(regexp = Skus.PATTERN) String sku) {
        return repository.findBySku(sku, faults.applyIfActive(CatalogFaults.SLOW_QUERY))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown product"));
    }

    @PostMapping("/{sku}/reservations")
    ReservationResponse reserve(@PathVariable @Pattern(regexp = Skus.PATTERN) String sku,
            @Valid @RequestBody ReservationRequest request) {
        if (faults.applyIfActive(CatalogFaults.TIMEOUT)) {
            ProductRepository.sleep(timeoutDelay);
        }
        Duration hold = faults.applyIfActive(CatalogFaults.POOL_EXHAUSTION) ? poolHold : Duration.ZERO;
        ProductRepository.ReservationResult result = repository.reserve(sku, request.quantity(), hold,
                Traces.currentTraceId(tracer));
        return switch (result.outcome()) {
            case RESERVED -> new ReservationResponse(sku, request.quantity(), result.product().stock());
            case NOT_FOUND -> throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown product");
            case INSUFFICIENT_STOCK -> throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient stock");
        };
    }
}
