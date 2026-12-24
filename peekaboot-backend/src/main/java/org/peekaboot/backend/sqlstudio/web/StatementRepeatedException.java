package org.peekaboot.backend.sqlstudio.web;

/** The statement was received before and may still run; the message is shown to the user. */
class StatementRepeatedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final boolean outcomeUnknown;

    /** {@code commit} is whether the statement's changes were to be committed. */
    StatementRepeatedException(boolean commit) {
        super("This statement was already received. It runs only once. It may still be running. "
                + (commit
                        ? "Its outcome is not known here: its changes may or may not have been committed."
                                + " Check the data before you run it again."
                        : "SQL Studio does not commit its changes. Try again for its answer."));
        this.outcomeUnknown = commit;
    }

    boolean outcomeUnknown() {
        return outcomeUnknown;
    }
}
