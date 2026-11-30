package dev.tracemind.checkout;

import dev.tracemind.common.db.QueryObserver;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Every checkout attempt, confirmed or failed, with its latency and trace ID: the data the SQL analysis runs on. */
@Repository
class OrderRepository {

    record StoredOrder(UUID id, String sku, int quantity, Long unitPriceCents, Long totalCents, String status,
            String failureReason, int httpStatus, BigDecimal latencyMs, String traceId, String requestId) {
    }

    static final String INSERT_SQL = """
            INSERT INTO checkout.orders (id, sku, quantity, unit_price_cents, total_cents, status, failure_reason,
                                         http_status, latency_ms, trace_id, request_id)
            VALUES (:id, :sku, :quantity, :unitPriceCents, :totalCents, :status, :failureReason,
                    :httpStatus, :latencyMs, :traceId, :requestId)""";
    static final String FIND_SQL = """
            SELECT id, sku, quantity, unit_price_cents, total_cents, status, failure_reason, http_status, latency_ms,
                   trace_id, request_id
            FROM checkout.orders WHERE id = :id""";

    private final JdbcClient jdbc;
    private final QueryObserver observer;

    OrderRepository(JdbcClient jdbc, QueryObserver observer) {
        this.jdbc = jdbc;
        this.observer = observer;
    }

    void insert(StoredOrder order) {
        observer.observe("insert_order", () -> jdbc.sql(INSERT_SQL).paramSource(order).update());
    }

    Optional<StoredOrder> find(UUID id) {
        return observer.observe("select_order",
                () -> jdbc.sql(FIND_SQL).param("id", id).query(StoredOrder.class).optional());
    }
}
