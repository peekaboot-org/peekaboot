package org.peekaboot.testingapp.messaging;

import java.io.Serial;

/** An {@link OrderPlaced} message names an order the database does not hold. */
public class UnknownOrderException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public UnknownOrderException(long orderId) {

        super("no order " + orderId);
    }
}
