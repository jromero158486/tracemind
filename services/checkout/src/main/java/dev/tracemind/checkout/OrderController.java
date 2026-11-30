package dev.tracemind.checkout;

import dev.tracemind.common.RequestIds;
import dev.tracemind.common.Skus;
import dev.tracemind.common.Traces;
import dev.tracemind.common.faults.FaultRegistry;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/orders")
class OrderController {

    record OrderRequest(@NotNull @Pattern(regexp = Skus.PATTERN) String sku,
            @Min(1) @Max(Skus.MAX_QUANTITY) int quantity) {
    }

    record Order(String orderId, String sku, int quantity, long unitPriceCents, long totalCents, String status) {
    }

    /** Why a checkout failed, as stored in {@code checkout.orders.failure_reason} and the orders counter. */
    enum FailureReason {
        UNKNOWN_SKU, OUT_OF_STOCK, CATALOG_ERROR, CATALOG_TIMEOUT, CATALOG_UNREACHABLE, PRICING_ERROR, INTERNAL_ERROR
    }

    private static final Logger log = LoggerFactory.getLogger(OrderController.class);

    private final CatalogClient catalog;
    private final FaultRegistry faults;
    private final OrderRepository orders;
    private final ObjectProvider<Tracer> tracer;
    private final MeterRegistry meters;
    private final DistributionSummary orderValue;

    OrderController(CatalogClient catalog, FaultRegistry faults, OrderRepository orders, ObjectProvider<Tracer> tracer,
            MeterRegistry meters) {
        this.catalog = catalog;
        this.faults = faults;
        this.orders = orders;
        this.tracer = tracer;
        this.meters = meters;
        this.orderValue = DistributionSummary.builder("tracemind.checkout.order.value")
                .description("Value of confirmed orders").baseUnit("cents").register(meters);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Order place(@Valid @RequestBody OrderRequest request) {
        long started = System.nanoTime();
        UUID id = UUID.randomUUID();
        CatalogClient.ProductView product = null;
        try {
            product = catalog.product(request.sku());
            // Priced before reserving, so a pricing failure never leaves stock reserved for an order that does not
            // exist.
            long total = faults.applyIfActive(CheckoutFaults.EXCEPTION)
                    ? PriceCalculator.thirdOffTotalUnrounded(product.priceCents(), request.quantity())
                    : PriceCalculator.standardTotal(product.priceCents(), request.quantity());
            catalog.reserve(request.sku(), request.quantity());
            Order order = new Order(id.toString(), product.sku(), request.quantity(), product.priceCents(), total,
                    "CONFIRMED");
            store(id, request, product.priceCents(), total, null, HttpStatus.CREATED.value(), started);
            count("confirmed", "none");
            orderValue.record(total);
            return order;
        } catch (RuntimeException e) {
            FailureReason reason = classify(e);
            Long price = product == null ? null : product.priceCents();
            try {
                store(id, request, price, null, reason, httpStatus(e), started);
            } catch (RuntimeException storeFailure) {
                // Never mask the original failure; the counter below still records it.
                log.warn("Could not store failed order {}: {}", id, storeFailure.toString());
            }
            count("failed", reason.name());
            throw e;
        }
    }

    @GetMapping("/{orderId}")
    Order get(@PathVariable UUID orderId) {
        return orders.find(orderId)
                .filter(o -> "CONFIRMED".equals(o.status()))
                .map(o -> new Order(o.id().toString(), o.sku(), o.quantity(), o.unitPriceCents(), o.totalCents(),
                        o.status()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown order"));
    }

    private void store(UUID id, OrderRequest request, Long unitPrice, Long total, FailureReason reason, int httpStatus,
            long startedNanos) {
        BigDecimal latencyMs = BigDecimal.valueOf(System.nanoTime() - startedNanos)
                .divide(BigDecimal.valueOf(1_000_000), 3, RoundingMode.HALF_UP);
        orders.insert(new OrderRepository.StoredOrder(id, request.sku(), request.quantity(), unitPrice, total,
                reason == null ? "CONFIRMED" : "FAILED", reason == null ? null : reason.name(), httpStatus, latencyMs,
                Traces.currentTraceId(tracer), MDC.get(RequestIds.MDC_KEY)));
    }

    private void count(String outcome, String reason) {
        meters.counter("tracemind.checkout.orders", "outcome", outcome, "reason", reason).increment();
    }

    static FailureReason classify(RuntimeException e) {
        if (e instanceof RestClientResponseException response) {
            return switch (response.getStatusCode().value()) {
                case 404 -> FailureReason.UNKNOWN_SKU;
                case 409 -> FailureReason.OUT_OF_STOCK;
                default -> FailureReason.CATALOG_ERROR;
            };
        }
        if (e instanceof ResourceAccessException) {
            // JDK HttpClient (Boot's default) reports HttpTimeoutException; other clients SocketTimeoutException.
            return hasCause(e, HttpTimeoutException.class) || hasCause(e, SocketTimeoutException.class)
                    ? FailureReason.CATALOG_TIMEOUT
                    : FailureReason.CATALOG_UNREACHABLE;
        }
        if (e instanceof RestClientException) {
            return FailureReason.CATALOG_ERROR;
        }
        if (e instanceof ArithmeticException) {
            return FailureReason.PRICING_ERROR;
        }
        return FailureReason.INTERNAL_ERROR;
    }

    /** The status {@code ApiExceptionHandler} will answer with for this failure. */
    static int httpStatus(RuntimeException e) {
        if (e instanceof RestClientResponseException response) {
            int code = response.getStatusCode().value();
            return code >= 500 ? 502 : code;
        }
        if (e instanceof ResourceAccessException) {
            return 504;
        }
        if (e instanceof RestClientException) {
            return 502;
        }
        return 500;
    }

    private static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }
}
