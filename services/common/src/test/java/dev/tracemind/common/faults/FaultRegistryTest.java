package dev.tracemind.common.faults;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.tracemind.common.faults.FaultRegistry.Scenario;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class FaultRegistryTest {

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-12T10:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    final MutableClock clock = new MutableClock();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    FaultRegistry registry(boolean enabled) {
        return new FaultRegistry(List.of(new Scenario("slow-query", "a"), new Scenario("timeout", "b")), enabled,
                clock, meters, new StaticListableBeanFactory().getBeanProvider(Tracer.class));
    }

    double gauge(String scenario) {
        return meters.get("tracemind.fault.active").tag("scenario", scenario).gauge().value();
    }

    @Test
    void activationExpiresOnItsOwnAndIsRecordedAsGroundTruth() {
        FaultRegistry faults = registry(true);
        assertThat(faults.isActive("slow-query")).isFalse();
        assertThat(gauge("slow-query")).isZero();

        FaultRegistry.ScenarioState state = faults.activate("slow-query", Duration.ofSeconds(30));
        assertThat(state.active()).isTrue();
        assertThat(state.expiresAt()).isEqualTo(clock.now.plusSeconds(30));
        assertThat(faults.isActive("slow-query")).isTrue();
        assertThat(faults.isActive("timeout")).isFalse();
        assertThat(gauge("slow-query")).isEqualTo(1.0);

        clock.now = clock.now.plusSeconds(30);
        assertThat(faults.isActive("slow-query")).isFalse();
        assertThat(gauge("slow-query")).isZero();
        assertThat(faults.history()).singleElement().satisfies(a -> {
            assertThat(a.endReason()).isEqualTo("expired");
            assertThat(a.endedAt()).isEqualTo(a.expiresAt());
        });
    }

    @Test
    void deactivateEndsEarlyAndReactivationReplaces() {
        FaultRegistry faults = registry(true);
        faults.activate("timeout", Duration.ofSeconds(60));
        clock.now = clock.now.plusSeconds(5);
        faults.activate("timeout", Duration.ofSeconds(60));
        clock.now = clock.now.plusSeconds(5);
        assertThat(faults.deactivate("timeout")).isTrue();
        assertThat(faults.deactivate("timeout")).isFalse();
        assertThat(faults.history()).extracting(FaultRegistry.Activation::endReason)
                .containsExactly("deactivated", "replaced");
    }

    @Test
    void appliedRequestsAreCountedOnlyWhileActive() {
        FaultRegistry faults = registry(true);
        assertThat(faults.applyIfActive("slow-query")).isFalse();
        faults.activate("slow-query", Duration.ofSeconds(10));
        assertThat(faults.applyIfActive("slow-query")).isTrue();
        assertThat(faults.applyIfActive("slow-query")).isTrue();
        assertThat(meters.get("tracemind.fault.applied").tag("scenario", "slow-query").counter().count())
                .isEqualTo(2.0);
    }

    @Test
    void rejectsDisabledUnknownAndOutOfBoundsActivations() {
        assertThatThrownBy(() -> registry(false).activate("slow-query", Duration.ofSeconds(30)))
                .isInstanceOf(FaultRegistry.FaultInjectionDisabledException.class);
        FaultRegistry faults = registry(true);
        assertThatThrownBy(() -> faults.activate("rm-rf", Duration.ofSeconds(30)))
                .isInstanceOf(FaultRegistry.UnknownScenarioException.class);
        assertThatThrownBy(() -> faults.activate("slow-query", Duration.ofSeconds(4)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> faults.activate("slow-query", Duration.ofMinutes(11)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(faults.isActive("slow-query")).isFalse();
    }
}
