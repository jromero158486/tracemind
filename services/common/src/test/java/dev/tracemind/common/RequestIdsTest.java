package dev.tracemind.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class RequestIdsTest {

    @ParameterizedTest
    @ValueSource(strings = {"demo-0001", "0f8fad5b-d9cb-469f-a165-70867728950e", "abc.DEF_123-xyz"})
    void acceptsWellFormedIds(String id) {
        assertThat(RequestIds.isValid(id)).isTrue();
        assertThat(RequestIds.acceptOrGenerate(id)).isEqualTo(id);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"short", "has space inside", "evil\r\nSet-Cookie: x", "<script>alert(1)</script>",
            "ünïcödé-request", "a-request-id-that-is-far-too-long-0123456789-0123456789-0123456789"})
    void rejectsMalformedIds(String id) {
        assertThat(RequestIds.isValid(id)).isFalse();
        String replacement = RequestIds.acceptOrGenerate(id);
        assertThat(replacement).isNotEqualTo(id);
        assertThat(RequestIds.isValid(replacement)).isTrue();
    }

    @Test
    void generatedIdsAreValidAndUnique() {
        String a = RequestIds.generate();
        String b = RequestIds.generate();
        assertThat(RequestIds.isValid(a)).isTrue();
        assertThat(a).isNotEqualTo(b);
    }
}
