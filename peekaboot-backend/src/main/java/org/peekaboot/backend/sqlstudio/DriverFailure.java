package org.peekaboot.backend.sqlstudio;

import java.sql.SQLException;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.masking.MaskingEngine;

/** What may be told of a driver's failure or warning, whose message can quote the statement, its data and a URL. */
public final class DriverFailure {

    private static final MaskingEngine MASKING = new MaskingEngine();

    private DriverFailure() {}

    /** For a log line: the exception's type, and its SQLSTATE where it has one. */
    public static String describe(Throwable failure) {
        String type = failure.getClass().getName();
        return failure instanceof SQLException sql && sql.getSQLState() != null
                ? type + ", SQLSTATE " + sql.getSQLState()
                : type;
    }

    /** For the user who ran the statement: the message, with the password of a URL in it masked. */
    public static @Nullable String masked(@Nullable String message) {
        return MASKING.maskPropertyValue(message);
    }
}
