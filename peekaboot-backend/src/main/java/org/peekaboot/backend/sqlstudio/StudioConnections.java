package org.peekaboot.backend.sqlstudio;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import net.ttddyy.dsproxy.proxy.ProxyJdbcObject;
import org.springframework.jdbc.datasource.ConnectionProxy;
import org.springframework.util.ClassUtils;

/** Borrows the connections SQL Studio runs statements on. */
// CloseResource: the caller closes the StudioConnection, which closes the one connection behind all its wrappers
@SuppressWarnings("PMD.CloseResource")
public final class StudioConnections {

    private static final boolean DATASOURCE_PROXY_PRESENT = isPresent("net.ttddyy.dsproxy.proxy.ProxyJdbcObject");
    private static final boolean SPRING_JDBC_PRESENT = isPresent("org.springframework.jdbc.datasource.ConnectionProxy");

    private final BiConsumer<DataSource, Connection> evict;
    private final Function<DataSource, DatabaseProduct> productOf;

    /**
     * @param evict takes a connection out of the DataSource's pool, or leaves it alone where it cannot
     * @param productOf what a DataSource connects to, unknown where only a connection could tell
     */
    public StudioConnections(
            BiConsumer<DataSource, Connection> evict, Function<DataSource, DatabaseProduct> productOf) {
        this.evict = evict;
        this.productOf = productOf;
    }

    /**
     * As {@link #open(DataSource, boolean)}. {@code check} hears the product before the connection is borrowed, where
     * it is known by then, so that a statement it refuses costs none.
     */
    public StudioConnection open(DataSource dataSource, boolean readOnly, Consumer<DatabaseProduct> check)
            throws SQLException {
        DatabaseProduct product = productOf.apply(dataSource);
        if (product != DatabaseProduct.UNKNOWN) {
            check.accept(product);
        }
        return open(dataSource, readOnly);
    }

    /** A connection with auto-commit off, borrowed through the DataSource and all its wrappers. */
    public StudioConnection open(DataSource dataSource, boolean readOnly) throws SQLException {
        try {
            return borrow(dataSource, readOnly);
        } catch (RuntimeException e) {
            // Hikari's when its first connection fails, and a routing DataSource's that has no target
            throw new SQLException(e.getMessage(), e);
        }
    }

    // whatever goes wrong, an Error included, must not keep the pool's connection
    @SuppressWarnings("PMD.AvoidCatchingGenericException")
    private StudioConnection borrow(DataSource dataSource, boolean readOnly) throws SQLException {
        Connection connection = dataSource.getConnection();
        StudioConnection studioConnection;
        try {
            // first, because a lazy proxy borrows on this call and could not declare the pool's SQLException in peel
            boolean ddlCommits = connection.getMetaData().dataDefinitionCausesTransactionCommit();
            Connection physical = peel(connection);
            studioConnection =
                    new StudioConnection(connection, physical, ddlCommits, () -> evict.accept(dataSource, physical));
        } catch (SQLException | RuntimeException | Error e) {
            closeAfter(e, connection);
            throw e;
        }
        try {
            studioConnection.begin(readOnly);
        } catch (SQLException | RuntimeException | Error e) {
            closeAfter(e, studioConnection);
            throw e;
        }
        return studioConnection;
    }

    /** The pool's own connection: eviction ignores a wrapper, and a lazy proxy swallows a change to read-only. */
    private static Connection peel(Connection connection) {
        Connection current = connection;
        while (true) {
            if (DATASOURCE_PROXY_PRESENT
                    && current instanceof ProxyJdbcObject proxy
                    && proxy.getTarget() instanceof Connection target) {
                current = target;
            } else if (SPRING_JDBC_PRESENT && current instanceof ConnectionProxy proxy) {
                current = proxy.getTargetConnection();
            } else {
                return current;
            }
        }
    }

    private static void closeAfter(Throwable failure, AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception e) {
            failure.addSuppressed(e);
        }
    }

    private static boolean isPresent(String className) {
        return ClassUtils.isPresent(className, StudioConnections.class.getClassLoader());
    }
}
