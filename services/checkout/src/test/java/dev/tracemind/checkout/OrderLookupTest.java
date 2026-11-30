package dev.tracemind.checkout;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OrderLookupTest {
    @Test
    void malformedOrderIdsAreRejectedBeforeTheRepositoryIsCalled() throws Exception {
        OrderRepository orders = mock(OrderRepository.class);
        OrderController controller = new OrderController(null, null, orders,
                new StaticListableBeanFactory().getBeanProvider(io.micrometer.tracing.Tracer.class),
                new SimpleMeterRegistry());
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        for (String invalid : List.of("a".repeat(36), "-".repeat(36), "not-a-uuid")) {
            mvc.perform(get("/api/orders/{id}", invalid)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(orders);
    }
}
