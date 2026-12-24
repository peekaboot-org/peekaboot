package org.peekaboot.backend.sqlstudio;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.sqlstudio.RunResult.Outcome;

/** Runs one statement on a connection of the application's own pool, and rolls it back unless told to commit. */
public final class StatementRunner {

    /** Rows the driver holds at a time. PostgreSQL's and MariaDB's hold the whole answer without it. */
    private static final int FETCH_SIZE = 50;

    /** It holds the whole answer for every fetch size but Integer.MIN_VALUE, which MariaDB's refuses. */
    private static final String MYSQL_DRIVER = "MySQL Connector/J";

    /** These may apply a row limit to a change and do only part of it, as SQL Server's drivers do. */
    private static final Set<DatabaseProduct> ROW_LIMIT_CUTS_CHANGES =
            EnumSet.of(DatabaseProduct.SQLSERVER, DatabaseProduct.UNKNOWN);

    /** Whose drivers say that DDL commits, so its refusal needs no connection. The others are asked over one. */
    private static final Set<DatabaseProduct> DDL_COMMITS =
            EnumSet.of(DatabaseProduct.H2, DatabaseProduct.MARIADB, DatabaseProduct.MYSQL);

    private final StudioConnections connections;
    private final RunningStatements running;
    private final int timeoutSeconds;

    public StatementRunner(StudioConnections connections, RunningStatements running, Duration timeout) {
        this.connections = connections;
        this.running = running;
        this.timeoutSeconds = RunningStatements.timeoutSeconds(timeout);
    }

    /**
     * Runs the statement {@code sql} holds. When this throws, SQL Studio has committed nothing, except perhaps with
     * an {@link OutcomeUnknownException}. A statement that commits by itself, as DDL does on MySQL, may have. After a
     * {@link ChangeStayedException} a table that takes no part in transactions keeps a change.
     *
     * @param id names the run for {@link RunningStatements#cancel}
     */
    public RunResult run(String id, String dataSourceName, DataSource dataSource, String sql, boolean commit)
            throws SQLException {
        try (RunningStatements.Claim claim = running.claim(id, dataSourceName);
                StudioConnection studio = connections.open(
                        dataSource, false, known -> allowed(sql, known, commit, DDL_COMMITS.contains(known)))) {
            DatabaseProduct product = studio.product();
            CheckedStatement checked = allowed(sql, product, commit, studio.ddlCommits());
            boolean commitsByItself = canCommitByItself(checked.kind(), studio);
            if (commitsByItself) {
                claim.mayCommitByItself();
            }
            RunResult result;
            try {
                result = execute(id, dataSourceName, studio, product, checked, commit);
                claim.finish();
            } catch (SQLException | RuntimeException e) {
                if (commitsByItself && connectionFailed(e)) {
                    throw new OutcomeUnknownException(e);
                }
                if (changeStays(studio, product, checked.changesRows(), e)) {
                    throw ChangeStayedException.certain(e);
                }
                throw e;
            }
            if (commit) {
                commit(studio);
                return result;
            }
            boolean changed = checked.changesRows() || result.updateCount() != null;
            return changeStays(studio, product, changed, null) ? result.notRolledBack() : result;
        }
    }

    private static CheckedStatement allowed(String sql, DatabaseProduct product, boolean commit, boolean ddlCommits) {
        CheckedStatement checked = StatementCheck.check(sql, product);
        checked.requireAllowed(commit, ddlCommits);
        return checked;
    }

    private static CheckedStatement countable(String sql, DatabaseProduct product) {
        CheckedStatement checked = StatementCheck.check(sql, product);
        if (!checked.isSelectOrWith()) {
            throw new StatementRefusedException("Only the rows of a SELECT or WITH statement can be counted.");
        }
        return checked;
    }

    private RunResult execute(
            String id,
            String dataSourceName,
            StudioConnection studio,
            DatabaseProduct product,
            CheckedStatement checked,
            boolean commit)
            throws SQLException {
        try (Statement statement = studio.connection().createStatement()) {
            setFetchSizeAndTimeout(statement, studio);
            if (checked.kind() == StatementKind.QUERY && !commit && !ROW_LIMIT_CUTS_CHANGES.contains(product)) {
                statement.setMaxRows(ResultReader.MAX_ROWS + 1);
            }
            boolean cancelRest = product == DatabaseProduct.SQLSERVER && !commit;
            return running.during(
                    id,
                    dataSourceName,
                    statement,
                    timeoutSeconds,
                    () -> execute(statement, checked, commit, cancelRest));
        }
    }

    /**
     * Whether a change stays that is rolled back. Throws a {@link ChangeStayedException} where the statement
     * {@code changed} something and the database cannot say. {@code failure} is what ended the statement, if any.
     */
    private static boolean changeStays(
            StudioConnection studio, DatabaseProduct product, boolean changed, @Nullable Exception failure) {
        if (product != DatabaseProduct.MYSQL && product != DatabaseProduct.MARIADB) {
            return false;
        }
        try {
            return studio.rollBackLeavesAChange();
        } catch (SQLException | RuntimeException e) {
            if (changed) {
                throw ChangeStayedException.possible(Objects.requireNonNullElse(failure, e));
            }
            return false;
        }
    }

    /** A procedure may hold a COMMIT. */
    private static boolean canCommitByItself(StatementKind kind, StudioConnection studio) {
        return kind == StatementKind.OTHER || (kind == StatementKind.DDL && studio.ddlCommits());
    }

    private void setFetchSizeAndTimeout(Statement statement, StudioConnection studio) throws SQLException {
        if (MYSQL_DRIVER.equals(studio.connection().getMetaData().getDriverName())) {
            // no query timeout, because the driver's own leaves an unread answer in the way of the rollback
            statement.setFetchSize(Integer.MIN_VALUE);
        } else {
            statement.setFetchSize(FETCH_SIZE);
            statement.setQueryTimeout(timeoutSeconds);
        }
    }

    /** Any other failure is the database's answer, and it has then rolled the change back. */
    private static void commit(StudioConnection studio) throws SQLException {
        try {
            studio.commit();
        } catch (SQLException e) {
            if (connectionFailed(e) || saysNothing(e.getSQLState())) {
                throw new OutcomeUnknownException(e);
            }
            throw e;
        } catch (RuntimeException e) {
            throw new OutcomeUnknownException(e);
        }
    }

    /** Class 08 is a failed connection, and 57P a server that ended it. */
    private static boolean connectionFailed(Exception failure) {
        String state = failure instanceof SQLException sql ? Objects.requireNonNullElse(sql.getSQLState(), "") : "";
        return state.startsWith("08") || state.startsWith("57P") || failure instanceof SQLRecoverableException;
    }

    /** General (HY), system (58) and internal (XX) errors, and 40003, which means completion unknown. */
    private static boolean saysNothing(@Nullable String state) {
        return state == null || state.matches("(HY|58|XX).*|40003");
    }

    /** How many rows a SELECT or WITH statement has, whatever it does being rolled back. */
    public long count(String id, String dataSourceName, DataSource dataSource, String sql) throws SQLException {
        try (RunningStatements.Claim claim = running.claim(id, dataSourceName);
                StudioConnection studio = connections.open(dataSource, true, known -> countable(sql, known))) {
            CheckedStatement checked = countable(sql, studio.product());
            long count;
            try (Statement statement = studio.connection().createStatement()) {
                statement.setQueryTimeout(timeoutSeconds);
                count = running.during(id, dataSourceName, statement, () -> count(statement, checked));
            }
            claim.finish();
            return count;
        }
    }

    /**
     * Reads a result to its end for a commit, because the statement may change something with each row.
     * {@code cancelRest}: whether to cancel what is left of any other, because closing it would read that.
     */
    private static RunResult execute(Statement statement, CheckedStatement checked, boolean commit, boolean cancelRest)
            throws SQLException {
        long started = System.nanoTime();
        ResultReader.Rows rows = new ResultReader.Rows(List.of(), List.of(), false, false);
        Long updateCount = null;
        List<String> warnings = null;
        if (statement.execute(checked.sql())) {
            try (ResultSet result = statement.getResultSet()) {
                rows = ResultReader.read(result);
                if (rows.moreRows() && commit) {
                    readToTheEnd(result);
                } else if (rows.moreRows() && cancelRest) {
                    statement.cancel();
                }
                if (checked.kind() == StatementKind.OTHER) {
                    readFurtherResults(statement);
                }
                if (!rows.moreRows()) {
                    // MySQL's driver forgets them when it closes the result, and may not ask before the last row
                    warnings = warningsOf(statement);
                }
            }
        } else {
            updateCount = changedRows(statement, checked.kind());
            if (checked.kind() == StatementKind.OTHER) {
                readFurtherResults(statement);
            }
        }
        if (warnings == null) {
            warnings = warningsOf(statement);
        }
        long durationMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
        return new RunResult(
                rows.columns(),
                rows.rows(),
                rows.moreRows(),
                rows.cutBySize(),
                updateCount,
                outcome(checked, updateCount != null, commit),
                durationMs,
                warnings);
    }

    /** PostgreSQL counts 0 rows for DDL, which would read as if nothing had changed. */
    private static long changedRows(Statement statement, StatementKind kind) throws SQLException {
        return kind == StatementKind.DDL ? -1 : statement.getUpdateCount();
    }

    /** A procedure may answer with several. MySQL's driver refuses the commit until each was read to its end. */
    private static void readFurtherResults(Statement statement) throws SQLException {
        boolean more = true;
        while (more) {
            if (statement.getMoreResults()) {
                // left to the statement to close, because MySQL's driver fails to while another result waits
                readToTheEnd(statement.getResultSet());
            } else {
                more = statement.getUpdateCount() >= 0;
            }
        }
    }

    @SuppressWarnings("PMD.EmptyControlStatement")
    private static void readToTheEnd(ResultSet result) throws SQLException {
        while (result.next()) {
            // nobody sees these rows
        }
    }

    /** A WITH statement is a query by its keyword and may still change rows. */
    private static Outcome outcome(CheckedStatement checked, boolean counted, boolean commit) {
        if (commit) {
            return Outcome.COMMITTED;
        }
        boolean read = checked.kind() == StatementKind.QUERY && !checked.changesRows() && !counted;
        return read ? Outcome.READ : Outcome.ROLLED_BACK;
    }

    private static List<String> warningsOf(Statement statement) throws SQLException {
        List<String> warnings = new ArrayList<>();
        for (SQLWarning warning = statement.getWarnings(); warning != null; warning = warning.getNextWarning()) {
            warnings.add(DriverFailure.masked(warning.getMessage()));
        }
        return warnings;
    }

    private static long count(Statement statement, CheckedStatement checked) throws SQLException {
        // on a line of its own, or a trailing line comment hides the closing parenthesis
        String count = "select count(*) from (" + checked.sql() + "\n) t";
        try (ResultSet result = statement.executeQuery(count)) {
            if (!result.next()) {
                throw new SQLException("The database answered the count with no row.");
            }
            return result.getLong(1);
        }
    }
}
