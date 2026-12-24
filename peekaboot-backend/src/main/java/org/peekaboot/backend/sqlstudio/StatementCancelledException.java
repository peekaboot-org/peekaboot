package org.peekaboot.backend.sqlstudio;

import org.jspecify.annotations.Nullable;

/** The user or the end of the application cancelled the statement; the message is shown to the user. */
public class StatementCancelledException extends RuntimeException {

    static final String BY_USER = "The statement was cancelled.";
    static final String BY_SHUTDOWN = "The statement was cancelled because the application is shutting down.";

    private static final long serialVersionUID = 1L;

    /**
     * {@code cause} is what the driver threw, null where it threw nothing. {@code mayHaveTakenEffect}: whether the
     * statement ran and can commit by itself.
     */
    StatementCancelledException(String message, boolean mayHaveTakenEffect, @Nullable Throwable cause) {
        super(OutcomeUnknownException.addTo(message, mayHaveTakenEffect), cause);
    }
}
