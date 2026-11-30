package dev.tracemind.checkout;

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
class CheckoutFaults {

    static final String EXCEPTION = "exception";

    static final List<Scenario> SCENARIOS = List.of(new Scenario(EXCEPTION,
            "Promotion pricing divides without a rounding mode; ArithmeticException for prices not divisible by 3"));

    @Bean
    FaultRegistry faultRegistry(@Value("${tracemind.faults.enabled:false}") boolean enabled, MeterRegistry meters,
            ObjectProvider<Tracer> tracer) {
        return new FaultRegistry(SCENARIOS, enabled, Clock.systemUTC(), meters, tracer);
    }
}
