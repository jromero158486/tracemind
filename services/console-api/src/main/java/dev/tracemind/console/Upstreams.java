package dev.tracemind.console;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;

final class Upstreams {

    private Upstreams() {
    }

    /** Bounded connect and read timeouts, no redirects: upstream locations come from configuration only. */
    static JdkClientHttpRequestFactory requestFactory(Duration timeout) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(timeout);
        return factory;
    }
}
