package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.order.NewOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** Every refusal of {@code POST /api/orders} is a problem, so the hub's cards can read its detail. */
class OrderApiProblemIT extends TestingAppITBase {

    private static final String GADGET = "GADGET-1";

    @Autowired
    @Qualifier("inventory")
    private JdbcClient inventory;

    @Test
    void anUnknownProductIsABadRequestProblem() {
        ResponseEntity<String> response = api.postJson("/api/orders", new NewOrder(1L, "NO-SUCH-PRODUCT", 1));

        JsonNode problem = assertProblem(response, HttpStatus.BAD_REQUEST);
        assertThat(problem.path("detail").asString("")).isEqualTo("no product NO-SUCH-PRODUCT");
    }

    @Test
    void tooManyUnitsIsAConflictProblem() {
        int stockBefore = stockOf(GADGET);

        ResponseEntity<String> response = api.postJson("/api/orders", new NewOrder(1L, GADGET, 100000));

        JsonNode problem = assertProblem(response, HttpStatus.CONFLICT);
        assertThat(problem.path("detail").asString("")).isEqualTo("not enough stock of GADGET-1 for 100000");
        assertThat(stockOf(GADGET)).isEqualTo(stockBefore);
    }

    @Test
    void anInvalidOrderIsABadRequestProblem() {
        ResponseEntity<String> response = api.postJson("/api/orders", new NewOrder(1L, GADGET, 0));

        JsonNode problem = assertProblem(response, HttpStatus.BAD_REQUEST);
        assertThat(problem.path("detail").asString("")).isNotEmpty();
    }

    private static JsonNode assertProblem(ResponseEntity<String> response, HttpStatus status) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        JsonNode problem = PeekabootApi.readJson(response.getBody());
        assertThat(problem.path("status").asInt()).isEqualTo(status.value());
        return problem;
    }

    private int stockOf(String sku) {
        return inventory
                .sql("SELECT quantity FROM stock WHERE sku = ?")
                .param(sku)
                .query(Integer.class)
                .single();
    }
}
