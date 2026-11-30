package dev.tracemind.console;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** RFC 9457 problem responses with a stable machine-readable {@code error} code; no stack traces or URLs leak. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class ConsoleExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ConsoleExceptionHandler.class);

    @ExceptionHandler(InvalidParameterException.class)
    ResponseEntity<ProblemDetail> invalid(InvalidParameterException e) {
        return problem(HttpStatus.BAD_REQUEST, "invalid_parameter", e.getMessage(), null);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> typeMismatch(MethodArgumentTypeMismatchException e) {
        return problem(HttpStatus.BAD_REQUEST, "invalid_parameter", "parameter '" + e.getName() + "' is malformed",
                null);
    }

    @ExceptionHandler(TraceNotFoundException.class)
    ResponseEntity<ProblemDetail> notFound(TraceNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "trace_not_found", e.getMessage(), null);
    }

    @ExceptionHandler(UpstreamException.class)
    ResponseEntity<ProblemDetail> upstream(UpstreamException e) {
        log.warn("{} (cause: {})", e.getMessage(), e.getCause() == null ? "-" : e.getCause().getClass().getSimpleName());
        HttpStatus status = e.timeout() ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        return problem(status, e.timeout() ? "upstream_timeout" : "upstream_error", e.getMessage(), e.upstream());
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail,
            String upstream) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("error", code);
        if (upstream != null) {
            body.setProperty("upstream", upstream);
        }
        return ResponseEntity.status(status).body(body);
    }
}
