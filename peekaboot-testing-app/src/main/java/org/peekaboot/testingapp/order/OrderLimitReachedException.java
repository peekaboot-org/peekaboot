package org.peekaboot.testingapp.order;

import java.io.Serial;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.CONFLICT)
public class OrderLimitReachedException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public OrderLimitReachedException(int limit) {

        super("The demo holds at most " + limit + " orders and resets them every hour.");
    }
}
