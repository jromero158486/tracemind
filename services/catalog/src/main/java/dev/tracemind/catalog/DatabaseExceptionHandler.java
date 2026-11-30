package dev.tracemind.catalog;

import dev.tracemind.common.ApiExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** No pooled connection within the Hikari timeout: answer 503 quickly instead of queueing indefinitely. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class DatabaseExceptionHandler {

    private final ApiExceptionHandler api;

    DatabaseExceptionHandler(ApiExceptionHandler api) {
        this.api = api;
    }

    @ExceptionHandler({CannotGetJdbcConnectionException.class, CannotCreateTransactionException.class})
    ResponseEntity<ProblemDetail> connectionUnavailable(Exception ex, HttpServletRequest request) {
        return api.serverError(request, ex, HttpStatus.SERVICE_UNAVAILABLE, "Database connection unavailable");
    }
}
