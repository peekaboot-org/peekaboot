package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.peekaboot.testingapp.inventory.Product;
import org.peekaboot.testingapp.repository.CartLineRepository;
import org.peekaboot.testingapp.shipping.ShippingRates;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.beans.factory.annotation.Autowired;

/** The cart page with no shipping service: the test profile leaves its address blank. */
@ResourceLock(OrderFixtures.CART)
class CartPageIT extends TestingAppITBase {

    @Autowired
    private CartLineRepository cartLines;

    @Autowired
    private InventoryRepository inventoryRepository;

    @BeforeEach
    void fillTheCart() {
        OrderFixtures.fillCart(cartLines);
    }

    @Test
    void theCartListsItsLinesShippingAndTotal() {
        Product widget = inventoryRepository.findProduct("WIDGET-1").orElseThrow();
        Product second = inventoryRepository.findProduct("WIDGET-2").orElseThrow();
        BigDecimal widgets = widget.price().multiply(BigDecimal.valueOf(2));

        String page;
        try (LogCapture logs = LogCapture.attach(ShippingRates.class)) {
            page = api.get("/cart");

            assertThat(logs.appender().list).as("no call, so nothing failed").isEmpty();
        }

        assertThat(page)
                .contains(widget.name(), second.name(), "id=\"scenario-banner\"", "href=\"/checkout\"")
                .contains(">" + widget.price() + "<", ">" + widgets + "<", ">" + second.price() + "<")
                .contains("<td id=\"shipping\">9.90</td>")
                .contains("<td id=\"total\">" + widgets.add(second.price()).add(new BigDecimal("9.90")) + "</td>");
    }
}
