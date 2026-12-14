package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.order.NewOrder;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/** With a cap of three orders, the order that reaches it is placed and the next is refused. */
@TestPropertySource(properties = "app.orders.limit=3")
class OrderLimitIT extends TestingAppITBase {

    private static final String WIDGET = "WIDGET-1";

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    @Autowired
    @Qualifier("inventory")
    private JdbcClient inventory;

    @BeforeEach
    void startWithNoOrders() {
        orderLineRepository.deleteAll();
        orderRepository.deleteAll();
    }

    @Test
    void theOrderThatReachesTheLimitIsPlaced() {
        seedOrders(2);

        ResponseEntity<String> response = api.postJson("/api/orders", new NewOrder(1L, WIDGET, 1));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(orderRepository.count()).isEqualTo(3);
    }

    @Test
    void theOrderPastTheLimitIsRefused() {
        seedOrders(3);
        int stockBefore = stockOfWidget();

        ResponseEntity<String> response = api.postJson("/api/orders", new NewOrder(1L, WIDGET, 1));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(PeekabootApi.readJson(response.getBody()).path("detail").asString(""))
                .as("the hub's card shows a refusal's detail")
                .isEqualTo("The demo holds at most 3 orders and resets them every hour.");
        assertThat(orderRepository.count()).isEqualTo(3);
        assertThat(stockOfWidget()).as("a refused order reserves no stock").isEqualTo(stockBefore);
    }

    @Test
    void theFormShowsTheResetMessage() {
        seedOrders(3);
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("customerId", "1");
        form.add("sku", WIDGET);
        form.add("quantity", "1");

        ResponseEntity<String> response = api.postForm("/orders", form);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).contains("resets them every hour");
    }

    private void seedOrders(int count) {
        for (int i = 0; i < count; i++) {
            OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, WIDGET);
        }
    }

    private int stockOfWidget() {
        return inventory
                .sql("SELECT quantity FROM stock WHERE sku = ?")
                .param(WIDGET)
                .query(Integer.class)
                .single();
    }
}
