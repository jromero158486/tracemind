package dev.tracemind.common;

import dev.tracemind.common.db.QueryObserver;
import dev.tracemind.common.eventpipe.EventPipeCaptureFilter;
import dev.tracemind.common.eventpipe.EventPipeReporter;
import dev.tracemind.eventpipe.Dsn;
import dev.tracemind.eventpipe.EventBuilder;
import dev.tracemind.eventpipe.EventPipeClient;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Locale;
import dev.tracemind.common.faults.FaultController;
import dev.tracemind.common.faults.FaultRegistry;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/** Wires request-ID propagation and error handling into every TraceMind service. */
@AutoConfiguration
public class TraceMindWebAutoConfiguration {

    /** Spring's ServerHttpObservationFilter runs at HIGHEST_PRECEDENCE + 1; we need its span to be current. */
    static final int REQUEST_ID_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    @Bean
    FilterRegistrationBean<RequestIdFilter> requestIdFilter(ObjectProvider<Tracer> tracer) {
        FilterRegistrationBean<RequestIdFilter> registration = new FilterRegistrationBean<>(new RequestIdFilter(tracer));
        registration.setOrder(REQUEST_ID_FILTER_ORDER);
        registration.addUrlPatterns("/api/*");
        return registration;
    }

    @Bean
    RestClientCustomizer requestIdRestClientCustomizer() {
        return builder -> builder.requestInterceptor(new RequestIdClientInterceptor());
    }

    /**
     * Health probes, Prometheus scrapes and lab control calls (scenario switches) would otherwise pollute the traces and
     * request metrics that the scenarios are meant to be diagnosed from.
     */
    @Bean
    ObservationPredicate skipOperationalObservations() {
        return (name, context) -> {
            if (context instanceof ServerRequestObservationContext server) {
                String uri = server.getCarrier().getRequestURI();
                return !(uri.startsWith("/actuator") || uri.startsWith("/internal/") || uri.startsWith("/api/lab/"));
            }
            if (context instanceof ClientRequestObservationContext client && client.getCarrier() != null) {
                String path = client.getCarrier().getURI().getPath();
                return path == null || !path.startsWith("/internal/");
            }
            return true;
        };
    }

    @Bean
    @ConditionalOnBean(FaultRegistry.class)
    FaultController faultController(FaultRegistry registry) {
        return new FaultController(registry);
    }

    @Bean
    @ConditionalOnMissingBean
    QueryObserver queryObserver(ObservationRegistry registry) {
        return new QueryObserver(registry);
    }

    @Bean
    ApiExceptionHandler apiExceptionHandler(ObjectProvider<Tracer> tracer, ObjectProvider<EventPipeReporter> eventPipe) {
        return new ApiExceptionHandler(tracer, eventPipe);
    }

    /** Exception capture into eventpipe, only when a DSN is configured ({@code TRACEMIND_EVENTPIPE_DSN}). */
    @Bean
    @ConditionalOnProperty("tracemind.eventpipe.dsn")
    EventPipeReporter eventPipeReporter(@Value("${tracemind.eventpipe.dsn}") String dsn,
            @Value("${spring.application.name:app}") String service,
            @Value("${DEPLOYMENT_ENVIRONMENT:local}") String environment,
            @Value("${tracemind.eventpipe.jaeger-url:http://127.0.0.1:16686}") String jaegerUrl,
            ObjectProvider<Tracer> tracer, ObjectProvider<MeterRegistry> meters) {
        EventPipeClient client = new EventPipeClient(Dsn.parse(dsn), EventPipeClient.Options.defaults(),
                outcome -> meters.ifAvailable(m -> m.counter("tracemind.eventpipe.events", "outcome",
                        outcome.name().toLowerCase(Locale.ROOT)).increment()));
        return new EventPipeReporter(client, new EventBuilder(List.of("dev.tracemind.")), service, environment,
                "tracemind@0.1.0", jaegerUrl, tracer);
    }

    @Bean
    @ConditionalOnProperty("tracemind.eventpipe.dsn")
    FilterRegistrationBean<EventPipeCaptureFilter> eventPipeCaptureFilter(EventPipeReporter reporter) {
        FilterRegistrationBean<EventPipeCaptureFilter> registration =
                new FilterRegistrationBean<>(new EventPipeCaptureFilter(reporter));
        registration.setOrder(REQUEST_ID_FILTER_ORDER + 1);
        registration.addUrlPatterns("/api/*");
        return registration;
    }
}
