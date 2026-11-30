package dev.tracemind.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class RequestParamsTest {

    private static final Instant NOW = Instant.parse("2026-11-02T12:00:00Z");
    private static final Duration MAX = Duration.ofHours(6);

    @Test
    void defaultsToTheLast15Minutes() {
        RequestParams.TimeWindow w = RequestParams.window(null, null, NOW, MAX);
        assertThat(w.end()).isEqualTo(NOW);
        assertThat(w.length()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void rejectsInvertedTooShortTooLongAndFutureWindows() {
        long now = NOW.toEpochMilli();
        assertThatThrownBy(() -> RequestParams.window(now, now - 60_000, NOW, MAX))
                .isInstanceOf(InvalidParameterException.class);
        assertThatThrownBy(() -> RequestParams.window(now - 10_000, now, NOW, MAX))
                .isInstanceOf(InvalidParameterException.class);
        assertThatThrownBy(() -> RequestParams.window(now - Duration.ofHours(7).toMillis(), now, NOW, MAX))
                .isInstanceOf(InvalidParameterException.class);
        assertThatThrownBy(() -> RequestParams.window(now, now + Duration.ofMinutes(10).toMillis(), NOW, MAX))
                .isInstanceOf(InvalidParameterException.class);
        assertThatThrownBy(() -> RequestParams.window(-5L, now, NOW, MAX))
                .isInstanceOf(InvalidParameterException.class);
    }

    @Test
    void servicesAreValidatedAndDeduplicated() {
        assertThat(RequestParams.services(null)).isEmpty();
        assertThat(RequestParams.services(" gateway,catalog,gateway ")).containsExactly("gateway", "catalog");
        for (String bad : new String[] {"Gateway", "gate way", "a\"}", "x,", "-x", "a".repeat(41)}) {
            assertThatThrownBy(() -> RequestParams.services(bad)).isInstanceOf(InvalidParameterException.class);
        }
        assertThatThrownBy(() -> RequestParams.services("s1,s2,s3,s4,s5,s6,s7,s8,s9,s10,s11,s12,s13,s14,s15,s16,"
                + "s17,s18,s19,s20,s21")).isInstanceOf(InvalidParameterException.class);
    }

    @Test
    void traceIdsAreNormalizedToW3cForm() {
        assertThat(RequestParams.traceId(" DD2A98E1E8CBC86D7DD2904D1EEFD870 "))
                .isEqualTo("dd2a98e1e8cbc86d7dd2904d1eefd870");
        assertThat(RequestParams.traceId("7dd2904d1eefd870")).isEqualTo("00000000000000007dd2904d1eefd870");
        for (String bad : new String[] {"", "xyz", "dd2a98e1e8cbc86d7dd2904d1eefd87", "../../etc/passwd"}) {
            assertThatThrownBy(() -> RequestParams.traceId(bad)).isInstanceOf(InvalidParameterException.class);
        }
    }

    @Test
    void limitsAreBounded() {
        assertThat(RequestParams.limit(null, 50, 200)).isEqualTo(50);
        assertThatThrownBy(() -> RequestParams.limit(0, 50, 200)).isInstanceOf(InvalidParameterException.class);
        assertThatThrownBy(() -> RequestParams.limit(201, 50, 200)).isInstanceOf(InvalidParameterException.class);
    }
}
