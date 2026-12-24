package org.peekaboot.backend.sqlstudio;

/** SQL Studio will not run the statement; the message says why and is shown to the user. */
public class StatementRefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public StatementRefusedException(String message) {
        super(message);
    }
}
