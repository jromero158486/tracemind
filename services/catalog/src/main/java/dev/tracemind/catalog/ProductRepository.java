package dev.tracemind.catalog;

import dev.tracemind.common.db.QueryObserver;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** PostgreSQL-backed catalog. Each scenario-affected method has the faulty variant next to the correct one. */
@Repository
public class ProductRepository {

    public enum ReservationOutcome { RESERVED, NOT_FOUND, INSUFFICIENT_STOCK }

    public record ReservationResult(ReservationOutcome outcome, Product product) {
    }

    private record Row(String sku, String name, long priceCents, int stock) {
        Product withSales(long unitsSold30d) {
            return new Product(sku, name, priceCents, stock, unitsSold30d);
        }
    }

    static final String PRODUCT_SQL = "SELECT sku, name, price_cents, stock FROM products WHERE sku = :sku";
    static final String PAGE_SQL = "SELECT sku, name, price_cents, stock FROM products ORDER BY sku LIMIT :limit";
    static final String SALES_SQL = "SELECT coalesce(sum(quantity), 0) FROM sales "
            + "WHERE sku = :sku AND sold_at >= now() - interval '30 days'";
    /** Same result as {@link #SALES_SQL}, but lower() on the column keeps the planner off the (sku, sold_at) index. */
    static final String SALES_SQL_NON_SARGABLE = "SELECT coalesce(sum(quantity), 0) FROM sales "
            + "WHERE lower(sku) = lower(:sku) AND sold_at >= now() - interval '30 days'";
    static final String PAGE_SALES_SQL = "SELECT sku, sum(quantity) AS sold FROM sales "
            + "WHERE sku IN (:skus) AND sold_at >= now() - interval '30 days' GROUP BY sku";
    static final String RESERVE_SQL = "UPDATE products SET stock = stock - :quantity "
            + "WHERE sku = :sku AND stock >= :quantity RETURNING sku, name, price_cents, stock";
    static final String EXISTS_SQL = "SELECT count(*) FROM products WHERE sku = :sku";
    static final String RECORD_SALE_SQL =
            "INSERT INTO sales (sku, quantity, trace_id) VALUES (:sku, :quantity, :traceId)";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final QueryObserver observer;

    public ProductRepository(JdbcClient jdbc, TransactionTemplate tx, QueryObserver observer) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.observer = observer;
    }

    /**
     * @param nPlusOne faulty variant: one sales query per product (1 + N statements) instead of one batched query
     */
    public List<Product> page(int limit, boolean nPlusOne) {
        List<Row> rows = observer.observe("select_product_page",
                () -> jdbc.sql(PAGE_SQL).param("limit", limit).query(Row.class).list());
        if (rows.isEmpty()) {
            return List.of();
        }
        if (nPlusOne) {
            return rows.stream().map(row -> row.withSales(sales(row.sku(), false))).toList();
        }
        Map<String, Long> sold = observer.observe("select_page_sales", () -> jdbc.sql(PAGE_SALES_SQL)
                .param("skus", rows.stream().map(Row::sku).toList())
                .query((rs, n) -> Map.entry(rs.getString("sku"), rs.getLong("sold")))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
        return rows.stream().map(row -> row.withSales(sold.getOrDefault(row.sku(), 0L))).toList();
    }

    /** @param nonSargable faulty variant: the sales lookup cannot use its index and scans the whole ledger */
    public Optional<Product> findBySku(String sku, boolean nonSargable) {
        Optional<Row> row = observer.observe("select_product",
                () -> jdbc.sql(PRODUCT_SQL).param("sku", sku).query(Row.class).optional());
        return row.map(r -> r.withSales(sales(sku, nonSargable)));
    }

    private long sales(String sku, boolean nonSargable) {
        String name = nonSargable ? "select_sales_30d_non_sargable" : "select_sales_30d";
        return observer.observe(name, () -> jdbc.sql(nonSargable ? SALES_SQL_NON_SARGABLE : SALES_SQL)
                .param("sku", sku).query(Long.class).single());
    }

    /**
     * Atomically decrements stock and records the sale.
     *
     * @param holdConnection faulty variant: time spent on slow work inside the transaction, i.e. while a pooled
     *     connection stays checked out
     */
    public ReservationResult reserve(String sku, int quantity, Duration holdConnection, String traceId) {
        return tx.execute(status -> {
            Optional<Row> updated = observer.observe("reserve_stock", () -> jdbc.sql(RESERVE_SQL)
                    .param("sku", sku).param("quantity", quantity).query(Row.class).optional());
            if (updated.isEmpty()) {
                long exists = observer.observe("select_product_exists",
                        () -> jdbc.sql(EXISTS_SQL).param("sku", sku).query(Long.class).single());
                return new ReservationResult(
                        exists == 0 ? ReservationOutcome.NOT_FOUND : ReservationOutcome.INSUFFICIENT_STOCK, null);
            }
            if (!holdConnection.isZero()) {
                sleep(holdConnection);
            }
            observer.observe("insert_sale", () -> jdbc.sql(RECORD_SALE_SQL)
                    .param("sku", sku).param("quantity", quantity).param("traceId", traceId).update());
            return new ReservationResult(ReservationOutcome.RESERVED, updated.get().withSales(0));
        });
    }

    static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
