package dev.tracemind.catalog;

import dev.tracemind.common.faults.FaultRegistry;
import dev.tracemind.common.faults.FaultRegistry.Scenario;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class CatalogFaults {

    static final String SLOW_QUERY = "slow-query";
    static final String N_PLUS_ONE = "n-plus-one";
    static final String TIMEOUT = "timeout";
    static final String POOL_EXHAUSTION = "pool-exhaustion";

    static final List<Scenario> SCENARIOS = List.of(
            new Scenario(SLOW_QUERY, "Product lookup runs a non-sargable sales query (full scan of the sales ledger)"),
            new Scenario(N_PLUS_ONE, "Product list issues one sales query per product instead of one batched query"),
            new Scenario(TIMEOUT, "Reservations stall past checkout's read timeout, so checkout gives up (504)"),
            new Scenario(POOL_EXHAUSTION,
                    "Reservations hold their DB connection during slow work; the small pool runs dry under load"));

    @Bean
    FaultRegistry faultRegistry(@Value("${tracemind.faults.enabled:false}") boolean enabled, MeterRegistry meters,
            ObjectProvider<Tracer> tracer) {
        return new FaultRegistry(SCENARIOS, enabled, Clock.systemUTC(), meters, tracer);
    }
}
