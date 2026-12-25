package org.peekaboot.testingapp.order;

import java.util.List;
import java.util.stream.Collectors;

/** One product of a placed order, as its event and message name it. */
public record OrderedItem(String sku, int quantity) {

    /** The items as a log line or a mail names them: {@code 2 x WIDGET-1, 1 x GADGET-1}. */
    public static String describe(List<OrderedItem> items) {

        return items.stream().map(item -> item.quantity() + " x " + item.sku()).collect(Collectors.joining(", "));
    }
}
