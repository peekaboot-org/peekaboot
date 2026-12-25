package org.peekaboot.testingapp.messaging;

/** The Kafka topics of orders and their returns. */
public final class OrderTopics {

    public static final String ORDERS_PLACED = "orders.placed";

    /** Spring Kafka 4's default dead-letter name for {@link #ORDERS_PLACED}. */
    public static final String ORDERS_PLACED_DLT = ORDERS_PLACED + "-dlt";

    public static final String PARTNER_ORDERS = "partner.orders";

    public static final String RETURNS_REQUESTED = "returns.requested";

    public static final String RETURNS_REQUESTED_DLT = RETURNS_REQUESTED + "-dlt";

    private OrderTopics() {}
}
