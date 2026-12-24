package org.peekaboot.backend.sqlstudio;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import net.osslabz.jdbc.DatabaseProduct;
import net.osslabz.jdbc.JdbcUrlParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One borrowed connection in a transaction that ends in a rollback unless it is committed. Closing it restores
 * auto-commit and read-only and evicts the connection. Where it cannot be evicted, on another pool than Hikari for
 * one, anything else the statement changed in the session reaches the application's next borrower.
 */
public final class StudioConnection implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(StudioConnection.class);

    /** What MySQL and MariaDB warn of when a rollback left a change to a table that takes no part in transactions. */
    private static final int ROLLBACK_NOT_COMPLETE = 1196;

    private final Connection connection;
    private final Connection physical;
    private final boolean ddlCommits;
    private final Runnable evict;
    private final boolean initialAutoCommit;
    private final boolean initialReadOnly;
    private boolean transactionEnded;

    /** {@code connection} is what the DataSource handed out, {@code physical} the pool's own behind it. */
    StudioConnection(Connection connection, Connection physical, boolean ddlCommits, Runnable evict)
            throws SQLException {
        this.connection = connection;
        this.physical = physical;
        this.ddlCommits = ddlCommits;
        this.evict = evict;
        this.initialAutoCommit = physical.getAutoCommit();
        this.initialReadOnly = physical.isReadOnly();
    }

    void begin(boolean readOnly) throws SQLException {
        physical.setAutoCommit(false);
        if (readOnly) {
            physical.setReadOnly(true);
        }
    }

    public Connection connection() {
        return connection;
    }

    /** Whether the database commits the transaction when it runs DDL. */
    public boolean ddlCommits() {
        return ddlCommits;
    }

    /**
     * What the connection's URL says. Where the parser does not know it, as with a driver that wraps another one, what
     * the driver reports, for the databases a statement runs differently on.
     */
    public DatabaseProduct product() throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        DatabaseProduct product = JdbcUrlParser.detectDatabaseProduct(metaData.getURL());
        return product == DatabaseProduct.UNKNOWN ? reportedProduct(metaData.getDatabaseProductName()) : product;
    }

    private static DatabaseProduct reportedProduct(String name) {
        return switch (name) {
            case "MySQL" -> DatabaseProduct.MYSQL;
            case "MariaDB" -> DatabaseProduct.MARIADB;
            case "PostgreSQL" -> DatabaseProduct.POSTGRESQL;
            case "Microsoft SQL Server" -> DatabaseProduct.SQLSERVER;
            default -> DatabaseProduct.UNKNOWN;
        };
    }

    public void commit() throws SQLException {
        connection.commit();
        transactionEnded = true;
    }

    /**
     * Rolls back on MySQL or MariaDB, and tells whether a change stayed all the same. As statements of its own, because
     * the driver's rollback keeps the warning to itself, and behind the wrappers, whose listeners need not see them.
     * {@link #close} still ends the transaction.
     */
    boolean rollBackLeavesAChange() throws SQLException {
        try (Statement statement = physical.createStatement()) {
            // MariaDB keeps the warning of the application's own rollback until a statement touches a table
            boolean warnedBefore = warnsOfAChangeThatStayed(statement);
            statement.execute("ROLLBACK");
            return !warnedBefore && warnsOfAChangeThatStayed(statement);
        }
    }

    private static boolean warnsOfAChangeThatStayed(Statement statement) throws SQLException {
        try (ResultSet warnings = statement.executeQuery("SHOW WARNINGS")) {
            while (warnings.next()) {
                if (warnings.getInt("Code") == ROLLBACK_NOT_COMPLETE) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Throws only where the transaction could not be rolled back, or an {@link Error}. */
    @Override
    public void close() throws SQLException {
        // the last resource closes first, and each closes whatever the others throw
        try (Step _ = () -> attempt("close the connection", connection::close);
                Step _ = () -> attempt("evict the connection", evict::run);
                Step _ = () -> attempt("restore read-only", () -> physical.setReadOnly(initialReadOnly));
                Step _ = () -> attempt("restore auto-commit", this::restoreAutoCommit)) {
            if (!transactionEnded) {
                rollBack();
            }
        }
    }

    private void rollBack() throws SQLException {
        try {
            attempt("roll back through the wrappers", () -> {
                connection.rollback();
                transactionEnded = true;
            });
        } finally {
            if (!transactionEnded) {
                rollBackBehindTheWrappers();
            }
        }
    }

    private void rollBackBehindTheWrappers() throws SQLException {
        try {
            physical.rollback();
            transactionEnded = true;
        } finally {
            // some databases commit when a connection closes
            if (!transactionEnded) {
                attempt("abort the connection", () -> physical.abort(Runnable::run));
            }
        }
    }

    private void restoreAutoCommit() throws SQLException {
        // turning it back on commits a transaction that is still open
        if (transactionEnded) {
            physical.setAutoCommit(initialAutoCommit);
        }
    }

    private static void attempt(String step, Step action) {
        try {
            action.close();
        } catch (SQLException | RuntimeException e) {
            log.warn("SQL Studio could not {}: {}", step, DriverFailure.describe(e));
        }
    }

    @FunctionalInterface
    private interface Step extends AutoCloseable {
        @Override
        void close() throws SQLException;
    }
}
