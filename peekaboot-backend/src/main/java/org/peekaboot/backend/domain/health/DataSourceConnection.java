package org.peekaboot.backend.domain.health;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The target of a DataSource.
 *
 * @param dataSource the DataSource bean's name
 * @param poolName the connection pool's name, null where Hikari generated it or there is no Hikari pool
 * @param product the product the JDBC URL names, as a constant such as {@code POSTGRESQL}
 * @param instance the SQL Server instance the URL names
 */
public record DataSourceConnection(
        String dataSource,
        @Nullable String poolName,
        String product,
        List<HealthConnection.Host> hosts,
        @Nullable String database,
        @Nullable String instance)
        implements HealthConnection {}
