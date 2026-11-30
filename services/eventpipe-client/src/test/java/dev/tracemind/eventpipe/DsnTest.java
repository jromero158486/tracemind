package dev.tracemind.eventpipe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DsnTest {

    @Test
    void parsesKeyProjectAndIngestUrl() {
        Dsn dsn = Dsn.parse("http://demo-key@127.0.0.1:8000/1");
        assertThat(dsn.ingestUrl()).hasToString("http://127.0.0.1:8000/api/1/events/");
        assertThat(dsn.publicKey()).isEqualTo("demo-key");
        assertThat(dsn.projectId()).isEqualTo("1");
        assertThat(dsn.authHeader()).startsWith("EventPipe key=demo-key, version=1, client=eventpipe.java/");
        assertThat(dsn.toString()).doesNotContain("demo-key");
    }

    @Test
    void keepsAPathPrefix() {
        assertThat(Dsn.parse("https://k@errors.example/eventpipe/42/").ingestUrl())
                .hasToString("https://errors.example/eventpipe/api/42/events/");
    }

    @Test
    void rejectsMalformedDsns() {
        for (String bad : new String[] {"", "ftp://k@h/1", "http://h/1", "http://k:secret@h/1", "http://k@h/abc",
                "http://k@h"}) {
            assertThatThrownBy(() -> Dsn.parse(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
