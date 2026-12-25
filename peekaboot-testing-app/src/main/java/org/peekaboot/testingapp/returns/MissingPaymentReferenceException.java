package org.peekaboot.testingapp.returns;

import java.io.Serial;

/** An order to refund holds no payment to send the money back to. */
public class MissingPaymentReferenceException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public MissingPaymentReferenceException(String orderReference) {

        super("cannot refund order " + orderReference + ": it has no payment reference, so it was never paid");
    }
}
