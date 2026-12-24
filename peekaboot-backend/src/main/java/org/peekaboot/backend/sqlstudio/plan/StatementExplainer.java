package org.peekaboot.backend.sqlstudio.plan;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import org.peekaboot.backend.sqlstudio.CheckedStatement;
import org.peekaboot.backend.sqlstudio.RunningStatements;
import org.peekaboot.backend.sqlstudio.SqlCall;
import org.peekaboot.backend.sqlstudio.StatementCheck;
import org.peekaboot.backend.sqlstudio.StatementKind;
import org.peekaboot.backend.sqlstudio.StatementRefusedException;
import org.peekaboot.backend.sqlstudio.StudioConnection;
import org.peekaboot.backend.sqlstudio.StudioConnections;

/**
 * Gets the database's plan of one statement. Databases call functions while they plan, so this happens on a read-only
 * connection and is rolled back, with timings or without.
 */
public final class StatementExplainer {

    private final StudioConnections connections;
    private final RunningStatements running;
    private final PlanReaders readers;
    private final int timeoutSeconds;

    public StatementExplainer(
            StudioConnections connections, RunningStatements running, PlanReaders readers, Duration timeout) {
        this.connections = connections;
        this.running = running;
        this.readers = readers;
        this.timeoutSeconds = RunningStatements.timeoutSeconds(timeout);
    }

    /**
     * The plan of the statement {@code sql} holds.
     *
     * @param id names the run for {@link RunningStatements#cancel}
     * @param timings runs the statement to measure it, which only a SELECT or WITH may ask for
     */
    public StatementPlan explain(String id, String dataSourceName, DataSource dataSource, String sql, boolean timings)
            throws SQLException {
        try (RunningStatements.Claim claim = running.claim(id, dataSourceName);
                StudioConnection studio =
                        connections.open(dataSource, true, known -> explainable(sql, known, timings))) {
            CheckedStatement checked = explainable(sql, studio.product(), timings);
            DatabaseMetaData metaData = studio.connection().getMetaData();
            String product = metaData.getDatabaseProductName();
            PlanReader reader = readers.forDatabase(metaData)
                    .orElseThrow(() ->
                            new StatementRefusedException("SQL Studio cannot explain statements on " + product + "."));
            StatementPlan plan =
                    reader.explain(studio.connection(), checked, timings, new ClaimedCall(id, dataSourceName));
            claim.finish();
            return plan;
        }
    }

    /** Of the other kinds, {@code analyze delete from t} for one would run behind an EXPLAIN. */
    private static CheckedStatement explainable(String sql, DatabaseProduct product, boolean timings) {
        CheckedStatement checked = StatementCheck.check(sql, product);
        if (checked.kind() != StatementKind.QUERY && checked.kind() != StatementKind.CHANGE) {
            throw new StatementRefusedException(
                    "Only a query or a change to rows can be explained, not this " + checked.keyword() + " statement.");
        }
        if (timings && !checked.isSelectOrWith()) {
            throw new StatementRefusedException(
                    "Real timings run the statement, so they need a SELECT or WITH statement.");
        }
        return checked;
    }

    private final class ClaimedCall implements PlanCall {

        private final String id;
        private final String dataSourceName;

        ClaimedCall(String id, String dataSourceName) {
            this.id = id;
            this.dataSourceName = dataSourceName;
        }

        @Override
        public <T> T run(Statement statement, SqlCall<T> call) throws SQLException {
            statement.setQueryTimeout(timeoutSeconds);
            return running.during(id, dataSourceName, statement, call);
        }
    }
}
