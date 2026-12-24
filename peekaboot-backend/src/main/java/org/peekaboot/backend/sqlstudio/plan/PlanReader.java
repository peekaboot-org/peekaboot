package org.peekaboot.backend.sqlstudio.plan;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import org.peekaboot.backend.sqlstudio.CheckedStatement;

/** Asks one kind of database for its plan of a statement and puts it into the words all of them share. */
public interface PlanReader {

    boolean supports(DatabaseMetaData metaData) throws SQLException;

    /**
     * The database's plan of {@code statement}, a query or a change to rows.
     *
     * @param timings runs the statement, a SELECT or WITH, to measure each step
     * @param call runs everything the reader sends to the database
     */
    StatementPlan explain(Connection connection, CheckedStatement statement, boolean timings, PlanCall call)
            throws SQLException;
}
