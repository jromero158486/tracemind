package dev.tracemind.common;

import dev.tracemind.common.eventpipe.EventPipeReporter;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.filter.ServerHttpObservationFilter;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Uniform RFC 9457 problem responses. Downstream 4xx are passed through unchanged, downstream 5xx become 502 and
 * unreachable/timed-out downstreams become 504, so callers can tell where an error originated. Server errors are
 * recorded on the server observation so the span is marked as failed, and reported to eventpipe when configured.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<EventPipeReporter> eventPipe;

    public ApiExceptionHandler(ObjectProvider<Tracer> tracer, ObjectProvider<EventPipeReporter> eventPipe) {
        this.tracer = tracer;
        this.eventPipe = eventPipe;
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            ConstraintViolationException.class})
    ResponseEntity<ProblemDetail> validation(Exception ex) {
        return problem(HttpStatus.BAD_REQUEST, "Request validation failed");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProblemDetail> status(ResponseStatusException ex) {
        return problem(ex.getStatusCode(), ex.getReason() == null ? "Request failed" : ex.getReason());
    }

    @ExceptionHandler(RestClientResponseException.class)
    ResponseEntity<ProblemDetail> downstream(RestClientResponseException ex, HttpServletRequest request) {
        HttpStatusCode code = ex.getStatusCode();
        if (code.is4xxClientError()) {
            return problem(code, "Downstream rejected the request (" + code.value() + ")");
        }
        record(request, ex);
        log.warn("Downstream server error {}", code.value());
        return problem(HttpStatus.BAD_GATEWAY, "Downstream service error (" + code.value() + ")");
    }

    @ExceptionHandler(ResourceAccessException.class)
    ResponseEntity<ProblemDetail> unreachable(ResourceAccessException ex, HttpServletRequest request) {
        record(request, ex);
        log.warn("Downstream unreachable or timed out: {}", ex.getClass().getSimpleName());
        return problem(HttpStatus.GATEWAY_TIMEOUT, "Downstream service unreachable or timed out");
    }

    @ExceptionHandler(RestClientException.class)
    ResponseEntity<ProblemDetail> invalidDownstreamResponse(RestClientException ex, HttpServletRequest request) {
        record(request, ex);
        log.warn("Downstream response could not be processed: {}", ex.getClass().getSimpleName());
        return problem(HttpStatus.BAD_GATEWAY, "Downstream service returned an invalid response");
    }

    /** For service-specific server errors: records the error on the span/observation and returns a problem body. */
    public ResponseEntity<ProblemDetail> serverError(HttpServletRequest request, Throwable error, HttpStatus status,
            String detail) {
        record(request, error);
        log.warn("{}: {}", detail, error.getClass().getSimpleName());
        return problem(status, detail);
    }

    /** Marks the current server span as failed and attaches the error to the HTTP server observation (metrics tag). */
    private void record(HttpServletRequest request, Throwable error) {
        ServerHttpObservationFilter.findObservationContext(request).ifPresent(ctx -> ctx.setError(error));
        Tracer t = tracer.getIfAvailable();
        Span span = t == null ? null : t.currentSpan();
        if (span != null) {
            span.error(error);
        }
        EventPipeReporter reporter = eventPipe.getIfAvailable();
        if (reporter != null) {
            reporter.capture(error, request, true, "spring_exception_handler");
        }
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatusCode status, String detail) {
        return ResponseEntity.status(status).body(ProblemDetail.forStatusAndDetail(status, detail));
    }
}
