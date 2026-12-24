package org.peekaboot.backend.sqlstudio;

import java.sql.SQLException;

/** Work on a statement: running it and reading its answer. */
@FunctionalInterface
public interface SqlCall<T> {

    T call() throws SQLException;
}
