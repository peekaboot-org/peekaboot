package org.peekaboot.testingapp.messaging;

/** The Kafka topics of the order pipeline. */
public final class OrderTopics {

    public static final String ORDERS_PLACED = "orders.placed";

    /** Spring Kafka 4's default dead-letter name for {@link #ORDERS_PLACED}. */
    public static final String ORDERS_PLACED_DLT = ORDERS_PLACED + "-dlt";

    public static final String PARTNER_ORDERS = "partner.orders";

    private OrderTopics() {}
}
