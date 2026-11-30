package dev.tracemind.console;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Upstream locations and the hard limits every console query is held to. */
@ConfigurationProperties("tracemind.console")
public record ConsoleProperties(
        @DefaultValue("http://localhost:16686") URI jaegerUrl,
        @DefaultValue("http://localhost:9090") URI prometheusUrl,
        @DefaultValue("jaeger") List<String> excludedServices,
        @DefaultValue("6h") Duration maxRange,
        @DefaultValue("200") int maxTraces,
        @DefaultValue("100") int topologyTracesPerService,
        @DefaultValue("5s") Duration upstreamTimeout,
        @DefaultValue("5s") Duration scrapeInterval,
        @DefaultValue("tracemind_traces_span_metrics") String metricPrefix) {
}
