package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/** The return form and its confirmation, with messaging off: the return is stored and waits. */
class ReturnPageIT extends TestingAppITBase {

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    @Autowired
    private JdbcClient orders;

    private CustomerOrder order;

    @BeforeEach
    void seedAnOrder() {
        order = OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, "WIDGET-1");
    }

    @Test
    void theFormNamesTheOrderItWasOpenedFor() {
        String page = api.get("/returns/new?order=" + order.getReference());

        assertThat(page)
                .contains("value=\"" + order.getReference() + "\"")
                .doesNotContain("id=\"scenario-banner\"", "role=\"alert\"");
    }

    @Test
    void aReturnIsStoredAndConfirmed() {
        ResponseEntity<String> requested = request(order.getReference(), "Too small");

        assertThat(requested.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        URI location = requested.getHeaders().getLocation();
        long id = orders.sql("SELECT id FROM return_request WHERE order_id = ?")
                .param(order.getId())
                .query(Long.class)
                .single();
        assertThat(location.getPath()).isEqualTo("/returns/" + id);
        assertThat(location.getQuery()).isEqualTo("via=" + TraceApiClient.traceIdOf(requested.getHeaders()));
        assertThat(orders.sql("SELECT reason || ' / ' || status FROM return_request WHERE id = ?")
                        .param(id)
                        .query(String.class)
                        .single())
                .isEqualTo("Too small / REQUESTED");
        assertThat(api.get(location.getPath()))
                .contains("We have received your return", order.getReference(), "REQUESTED");
    }

    @Test
    void anUnknownOrderNumberIsShownOnTheForm() {
        String reason = "Too small, " + order.getReference();

        ResponseEntity<String> refused = request("PK-NONE", reason);

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refused.getBody())
                .contains("role=\"alert\"", "We have no order with the number PK-NONE.")
                .contains("value=\"PK-NONE\"", "value=\"" + reason + "\"");
        assertThat(orders.sql("SELECT count(*) FROM return_request WHERE reason = ?")
                        .param(reason)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /** The form caps the field, so only a hand-made request gets this far. */
    @Test
    void aReasonTooLongToStoreIsShownOnTheForm() {
        ResponseEntity<String> refused = request(order.getReference(), "x".repeat(201));

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refused.getBody()).contains("role=\"alert\"", "Please keep the reason to 200 characters.");
        assertThat(orders.sql("SELECT count(*) FROM return_request WHERE order_id = ?")
                        .param(order.getId())
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void anUnknownReturnHasNoConfirmation() {
        assertThat(api.statusOf("/returns/999999")).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private ResponseEntity<String> request(String reference, String reason) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("order", reference);
        form.add("reason", reason);
        return api.postForm("/returns", form);
    }
}
