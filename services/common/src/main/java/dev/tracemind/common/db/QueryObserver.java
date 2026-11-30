package dev.tracemind.common.db;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.function.Supplier;

/**
 * One observation per SQL statement: a child span named {@code db <query>} in the trace and a
 * {@code tracemind_db_query_seconds{db_query=...}} timer in Prometheus, so N+1 patterns and slow statements are visible.
 */
public class QueryObserver {

    private final ObservationRegistry registry;

    public QueryObserver(ObservationRegistry registry) {
        this.registry = registry;
    }

    public <T> T observe(String query, Supplier<T> action) {
        return Observation.createNotStarted("tracemind.db.query", registry)
                .contextualName("db " + query)
                .lowCardinalityKeyValue("db.system", "postgresql")
                .lowCardinalityKeyValue("db.query", query)
                .observe(action);
    }
}
