package org.peekaboot.backend.datasource;

import com.zaxxer.hikari.HikariConfigMXBean;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import com.zaxxer.hikari.pool.ProxyConnection;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ReflectionUtils;

/**
 * Reads a Hikari pool's sizing for the ready banner, its configured JDBC URL for the health
 * endpoint and its live state for SQL Studio, and evicts the connections SQL Studio used. The only
 * backend class that names a HikariCP type: HikariPoolInfoConfiguration and
 * DataSourceHealthConnectionsConfiguration create it under a HikariDataSource class condition
 * only, so an application on another pool never loads it and {@code ApplicationReadyListener} stays
 * free of Hikari references.
 */
public final class HikariPoolInfo {

    private static final Logger log = LoggerFactory.getLogger(HikariPoolInfo.class);

    private final AtomicBoolean warnedOfUnknownOwner = new AtomicBoolean();

    /** The pool settings the banner reports. */
    public record PoolSettings(int minimumIdle, int maximumPoolSize, long connectionTimeoutMs) {}

    /** Empty for a DataSource that is not a Hikari pool. */
    // CloseResource: the pool is the application's own Spring bean, merely borrowed here
    // to read its settings - closing it would break the app
    @SuppressWarnings("PMD.CloseResource")
    public Optional<PoolSettings> settingsOf(DataSource dataSource) {
        if (!(dataSource instanceof HikariDataSource hikariDataSource)) {
            return Optional.empty();
        }
        HikariConfigMXBean config = hikariDataSource.getHikariConfigMXBean();
        return Optional.of(
                new PoolSettings(config.getMinimumIdle(), config.getMaximumPoolSize(), config.getConnectionTimeout()));
    }

    /**
     * The pool's configured JDBC URL, through any proxy that wraps it. Empty for a DataSource that is
     * no Hikari pool, has no URL, or fails to unwrap. Never opens a connection.
     */
    public Optional<String> jdbcUrlOf(DataSource dataSource) {
        return poolOf(dataSource).map(HikariDataSource::getJdbcUrl);
    }

    /**
     * What the pool hands its driver beside the JDBC URL, through any proxy. Empty where it connects through a
     * DataSource instead, and so without the URL. The values can hold a password.
     */
    public Optional<Properties> driverPropertiesOf(DataSource dataSource) {
        return poolOf(dataSource)
                .filter(pool -> pool.getDataSource() == null && pool.getDataSourceClassName() == null)
                .map(HikariDataSource::getDataSourceProperties);
    }

    /** The pool's name, through any proxy. Empty for no Hikari pool and for one neither named nor started yet. */
    public Optional<String> poolNameOf(DataSource dataSource) {
        return poolOf(dataSource).map(HikariDataSource::getPoolName);
    }

    /** The schema the pool is configured with, through any proxy. Empty for no Hikari pool and for none configured. */
    public Optional<String> schemaOf(DataSource dataSource) {
        return poolOf(dataSource).map(HikariDataSource::getSchema).filter(schema -> !schema.isBlank());
    }

    /** The pool's current numbers, through any proxy. A pool that has not started has no connections yet. */
    public Optional<PoolState> stateOf(DataSource dataSource) {
        return poolOf(dataSource).map(HikariPoolInfo::stateOf);
    }

    private static PoolState stateOf(HikariDataSource hikariDataSource) {
        int max = hikariDataSource.getMaximumPoolSize();
        int minimumIdle = hikariDataSource.getMinimumIdle();
        boolean autoCommit = hikariDataSource.isAutoCommit();
        HikariPoolMXBean pool = hikariDataSource.getHikariPoolMXBean();
        if (pool == null) {
            return new PoolState(0, 0, 0, 0, max, autoCommit, IdleLevel.of(0, 0, 0, 0, max, minimumIdle));
        }
        int idle = pool.getIdleConnections();
        int waiting = pool.getThreadsAwaitingConnection();
        int total = pool.getTotalConnections();
        int active = pool.getActiveConnections();
        return new PoolState(
                idle,
                active,
                waiting,
                total,
                max,
                autoCommit,
                IdleLevel.of(idle, active, waiting, total, max, minimumIdle));
    }

    /**
     * Takes the connection out of the pool, which closes it instead of lending it again. False, with nothing
     * changed, unless it is Hikari's own connection and came from the pool this DataSource unwraps to.
     */
    public boolean evict(DataSource dataSource, Connection connection) {
        Optional<HikariDataSource> pool = poolOf(dataSource).filter(candidate -> lent(candidate, connection));
        pool.ifPresent(owner -> owner.evictConnection(connection));
        return pool.isPresent();
    }

    // Hikari does not check this itself, and evicting through another pool loses the slot for good
    private boolean lent(HikariDataSource hikariDataSource, Connection connection) {
        if (!(connection instanceof ProxyConnection)) {
            return false;
        }
        Object owner = ownerOf(connection);
        if (owner == null) {
            warnOnceThatConnectionsAreNotEvicted();
            return false;
        }
        return owner.equals(hikariDataSource.getHikariPoolMXBean());
    }

    /** The pool behind Hikari's own connection, null where Hikari's internals, the only way to it, do not show it. */
    private static @Nullable Object ownerOf(Connection connection) {
        Object poolEntry = invoke(connection, ProxyConnection.class, "getPoolEntry");
        return poolEntry == null ? null : invoke(poolEntry, poolEntry.getClass(), "getPoolBase");
    }

    private void warnOnceThatConnectionsAreNotEvicted() {
        if (warnedOfUnknownOwner.compareAndSet(false, true)) {
            log.warn("Cannot tell which pool a Hikari connection belongs to. SQL Studio returns its connections to the"
                    + " pool instead of closing them, so session settings a statement changed can reach the"
                    + " application.");
        }
    }

    private static @Nullable Object invoke(Object target, Class<?> type, String methodName) {
        Method method = ReflectionUtils.findMethod(type, methodName);
        if (method == null) {
            return null;
        }
        try {
            ReflectionUtils.makeAccessible(method);
            return ReflectionUtils.invokeMethod(method, target);
        } catch (RuntimeException e) {
            // Hikari on the module path does not open its package
            return null;
        }
    }

    private static Optional<HikariDataSource> poolOf(DataSource dataSource) {
        try {
            // DataSource is a java.sql.Wrapper: this sees through proxies that delegate unwrap
            if (dataSource.isWrapperFor(HikariDataSource.class)) {
                return Optional.of(dataSource.unwrap(HikariDataSource.class));
            }
        } catch (SQLException | RuntimeException | AbstractMethodError e) {
            // a routing DataSource without a default target throws outside a routing context, and jTDS lacks the method
            return Optional.empty();
        }
        return Optional.empty();
    }
}
