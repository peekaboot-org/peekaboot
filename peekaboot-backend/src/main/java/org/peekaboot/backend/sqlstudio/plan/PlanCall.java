package org.peekaboot.backend.sqlstudio.plan;

import java.sql.SQLException;
import java.sql.Statement;
import org.peekaboot.backend.sqlstudio.SqlCall;

/** Runs a reader's work on a statement so that it can be cancelled and times out. */
public interface PlanCall {

    <T> T run(Statement statement, SqlCall<T> call) throws SQLException;
}
