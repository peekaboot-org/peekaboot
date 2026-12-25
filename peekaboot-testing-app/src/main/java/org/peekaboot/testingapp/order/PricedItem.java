package org.peekaboot.testingapp.order;

import java.math.BigDecimal;
import org.peekaboot.testingapp.entity.OrderLine;
import org.peekaboot.testingapp.inventory.Product;

/** A product and how many of it, at the inventory's price. */
public record PricedItem(Product product, int quantity) {

    public BigDecimal total() {

        return product.price().multiply(BigDecimal.valueOf(quantity));
    }

    OrderLine toOrderLine() {

        OrderLine line = new OrderLine();
        line.setSku(product.sku());
        line.setQuantity(quantity);
        line.setUnitPrice(product.price());
        return line;
    }
}
