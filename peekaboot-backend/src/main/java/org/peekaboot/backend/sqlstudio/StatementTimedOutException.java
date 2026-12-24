package org.peekaboot.backend.sqlstudio;

import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.text.CountFormat;

/** The statement reached its query timeout; the message is shown to the user. */
public class StatementTimedOutException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The last two parameters are those of {@link StatementCancelledException}. */
    public StatementTimedOutException(int seconds, boolean mayHaveTakenEffect, @Nullable Throwable cause) {
        super(
                OutcomeUnknownException.addTo(
                        "The statement was stopped after " + CountFormat.of(seconds, "second") + ".",
                        mayHaveTakenEffect),
                cause);
    }
}
