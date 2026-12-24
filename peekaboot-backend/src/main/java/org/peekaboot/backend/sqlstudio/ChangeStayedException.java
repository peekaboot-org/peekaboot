package org.peekaboot.backend.sqlstudio;

/**
 * The statement failed or was stopped, and what it had changed by then stayed or may have. The message says so to the
 * user, beside that of the cause, which is what ended the statement.
 */
public final class ChangeStayedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private ChangeStayedException(String message, Exception cause) {
        super(message, cause);
    }

    static ChangeStayedException certain(Exception cause) {
        return new ChangeStayedException(
                "The statement had changed a table that does not take part in transactions, such as a MyISAM table."
                        + " That change stayed.",
                cause);
    }

    static ChangeStayedException possible(Exception cause) {
        return new ChangeStayedException(
                "SQL Studio could not check the rollback. If the table does not take part in transactions, such as a"
                        + " MyISAM table, what the statement had changed stayed.",
                cause);
    }
}
