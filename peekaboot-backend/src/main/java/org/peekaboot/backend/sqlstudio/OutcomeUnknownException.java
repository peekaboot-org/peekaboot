package org.peekaboot.backend.sqlstudio;

/** Nobody can say whether the change was committed; the message is shown to the user. */
public class OutcomeUnknownException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public OutcomeUnknownException(Exception cause) {
        super(
                "The database gave no clear answer, so the change may or may not have been committed. Check the"
                        + " data before you run it again. The driver said: " + cause.getMessage(),
                cause);
    }

    static String addTo(String message, boolean mayHaveTakenEffect) {
        return mayHaveTakenEffect
                ? message + " It may have taken effect all the same, because the database can commit it by itself."
                : message;
    }
}
