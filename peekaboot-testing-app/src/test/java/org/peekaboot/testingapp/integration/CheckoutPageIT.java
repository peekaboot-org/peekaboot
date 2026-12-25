package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.peekaboot.testingapp.repository.CartLineRepository;
import org.peekaboot.testingapp.repository.OrderLineRepository;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.util.LinkedMultiValueMap;

/** The checkout page and its payment, with no payment service: the test profile leaves its address blank. */
@TestPropertySource(properties = "app.orders.limit=3")
@Isolated("counts and deletes every order, in the database it shares with OrderLimitIT")
class CheckoutPageIT extends TestingAppITBase {

    @Autowired
    private CartLineRepository cartLines;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderLineRepository orderLineRepository;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    @Qualifier("inventory")
    private JdbcClient inventory;

    @BeforeEach
    void fillTheCart() {
        orderLineRepository.deleteAll();
        orderRepository.deleteAll();
        OrderFixtures.fillCart(cartLines);
    }

    @AfterEach
    void restock() {
        inventoryRepository.restockAll();
    }

    @Test
    void thePageListsTheCartWithPricesAndTotal() {
        BigDecimal widget = priceOf("WIDGET-1");
        BigDecimal second = priceOf("WIDGET-2");
        BigDecimal widgets = widget.multiply(BigDecimal.valueOf(2));

        String page = api.get("/checkout");

        assertThat(page)
                .contains(nameOf("WIDGET-1"), nameOf("WIDGET-2"), "id=\"scenario-banner\"")
                .contains(">" + widget + "<", ">" + widgets + "<", ">" + second + "<")
                .contains(">" + widgets.add(second) + "<");
    }

    @Test
    void payingLandsOnTheOrderAsPaid() {
        ResponseEntity<String> paid = pay();

        assertThat(paid.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        URI location = paid.getHeaders().getLocation();
        CustomerOrder order = orderRepository.findAll().getFirst();
        assertThat(location.getPath()).isEqualTo("/checkout/" + order.getReference());
        assertThat(location.getQuery()).isEqualTo("via=" + TraceApiClient.traceIdOf(paid.getHeaders()));
        assertThat(order.getStatus()).isEqualTo("PAID");
        assertThat(order.getPaymentReference()).startsWith("PAY-");
        assertThat(orderLineRepository.findByOrderId(order.getId()))
                .extracting(line -> line.getQuantity() + " x " + line.getSku())
                .containsExactly("2 x WIDGET-1", "1 x WIDGET-2");

        String confirmation = api.get(location.getPath());

        assertThat(confirmation)
                .contains(order.getReference(), "PAID", order.getPaymentReference(), "id=\"scenario-banner\"");
    }

    @Test
    void theApiPaysForTheCartAndNamesTheOrder() {
        ResponseEntity<String> paid = api.postJson("/api/checkout", Map.of());

        assertThat(paid.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(PeekabootApi.readJson(paid.getBody()).path("reference").asString())
                .isEqualTo(orderRepository.findAll().getFirst().getReference());
    }

    @Test
    void anUnknownOrderHasNoConfirmation() {
        assertThat(api.statusOf("/checkout/PK-NONE")).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void anUnpaidOrderHasNoConfirmation() {
        CustomerOrder unpaid = OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, "WIDGET-1");

        assertThat(api.statusOf("/checkout/" + unpaid.getReference())).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void aCartThatCannotBeFilledReservesNothing() {
        setStock("WIDGET-2", 0);
        int widgets = inventoryRepository.stockLevel("WIDGET-1");

        ResponseEntity<String> refused = pay();

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(inventoryRepository.stockLevel("WIDGET-1")).isEqualTo(widgets);
        assertThat(orderRepository.count()).isZero();
    }

    @Test
    void theOrderLimitStopsTheCheckout() {
        for (int i = 0; i < 3; i++) {
            OrderFixtures.seedOrder(orderRepository, orderLineRepository, 1L, "WIDGET-1");
        }

        ResponseEntity<String> refused = pay();
        ResponseEntity<String> refusedByApi = api.postJson("/api/checkout", Map.of());

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(refusedByApi.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(orderRepository.count()).isEqualTo(3);
    }

    @Test
    void twoCheckoutsAtOnceForTheLastItemsSellThemOnce() {
        setStock("WIDGET-1", 2);
        setStock("WIDGET-2", 1);
        Supplier<HttpStatus> checkout =
                () -> HttpStatus.valueOf(pay().getStatusCode().value());

        CompletableFuture<HttpStatus> first = CompletableFuture.supplyAsync(checkout);
        CompletableFuture<HttpStatus> second = CompletableFuture.supplyAsync(checkout);

        assertThat(List.of(first.join(), second.join()))
                .containsExactlyInAnyOrder(HttpStatus.FOUND, HttpStatus.CONFLICT);
        assertThat(inventoryRepository.stockLevel("WIDGET-1")).isZero();
        assertThat(inventoryRepository.stockLevel("WIDGET-2")).isZero();
        assertThat(orderRepository.count()).isEqualTo(1);
    }

    private ResponseEntity<String> pay() {
        return api.postForm("/checkout", new LinkedMultiValueMap<>());
    }

    private void setStock(String sku, int quantity) {
        inventory
                .sql("UPDATE stock SET quantity = ? WHERE sku = ?")
                .param(quantity)
                .param(sku)
                .update();
    }

    private BigDecimal priceOf(String sku) {
        return inventoryRepository.findProduct(sku).orElseThrow().price();
    }

    private String nameOf(String sku) {
        return inventoryRepository.findProduct(sku).orElseThrow().name();
    }
}
