package dev.tracemind.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.checkout.OrderController.FailureReason;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

class FailureReasonTest {

    private static HttpClientErrorException client(HttpStatus status) {
        return HttpClientErrorException.create(status, status.getReasonPhrase(), HttpHeaders.EMPTY, new byte[0],
                StandardCharsets.UTF_8);
    }

    @Test
    void classifiesDownstreamFailuresTheWayTheyAreAnswered() {
        assertThat(OrderController.classify(client(HttpStatus.NOT_FOUND))).isEqualTo(FailureReason.UNKNOWN_SKU);
        assertThat(OrderController.classify(client(HttpStatus.CONFLICT))).isEqualTo(FailureReason.OUT_OF_STOCK);
        HttpServerErrorException unavailable = HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE, "x",
                HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8);
        assertThat(OrderController.classify(unavailable)).isEqualTo(FailureReason.CATALOG_ERROR);
        assertThat(OrderController.httpStatus(unavailable)).isEqualTo(502);
        assertThat(OrderController.httpStatus(client(HttpStatus.CONFLICT))).isEqualTo(409);
    }

    @Test
    void separatesTimeoutsFromUnreachableCatalog() {
        assertThat(OrderController.classify(new ResourceAccessException("t", new HttpTimeoutException("request timed out"))))
                .isEqualTo(FailureReason.CATALOG_TIMEOUT);
        assertThat(OrderController.classify(new ResourceAccessException("t", new SocketTimeoutException("read"))))
                .isEqualTo(FailureReason.CATALOG_TIMEOUT);
        ResourceAccessException refused = new ResourceAccessException("c", new ConnectException("refused"));
        assertThat(OrderController.classify(refused)).isEqualTo(FailureReason.CATALOG_UNREACHABLE);
        assertThat(OrderController.httpStatus(refused)).isEqualTo(504);
    }

    @Test
    void pricingBugIsItsOwnReason() {
        assertThat(OrderController.classify(new ArithmeticException("Non-terminating decimal expansion")))
                .isEqualTo(FailureReason.PRICING_ERROR);
        assertThat(OrderController.classify(new IllegalStateException())).isEqualTo(FailureReason.INTERNAL_ERROR);
    }
}
