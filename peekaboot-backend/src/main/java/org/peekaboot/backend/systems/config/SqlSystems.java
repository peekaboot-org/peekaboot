package org.peekaboot.backend.systems.config;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.domain.health.DataSourceConnection;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.DeclaredSystemsReader;
import org.peekaboot.backend.systems.HostPorts;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;

/** The data sources the app's DB health connections describe, one SQL system each. */
public final class SqlSystems implements DeclaredSystemsReader {

    private static final String COMPONENT = "db";

    private final Supplier<List<HealthConnectionSource>> sources;
    private final Function<String, Optional<String>> schemaOfBean;

    /** {@code schemaOfBean} gives the schema a data source bean's pool is configured with. */
    public SqlSystems(Supplier<List<HealthConnectionSource>> sources, Function<String, Optional<String>> schemaOfBean) {
        this.sources = sources;
        this.schemaOfBean = schemaOfBean;
    }

    @Override
    public List<DeclaredSystem> read() {
        return sources.get().stream()
                .filter(source -> COMPONENT.equals(source.component()))
                .flatMap(source -> source.connections().values().stream())
                .filter(DataSourceConnection.class::isInstance)
                .map(DataSourceConnection.class::cast)
                .map(this::declared)
                .toList();
    }

    private DeclaredSystem declared(DataSourceConnection connection) {
        SystemKey key = connection.poolName() == null
                ? SystemKey.sqlBean(connection.dataSource())
                : SystemKey.sqlPool(connection.poolName());
        SystemDetails details = SystemDetails.empty()
                .withProduct(SystemNames.displayName(connection.product()))
                .withDatabase(namedDatabase(connection.database()))
                .withSchema(schemaOfBean.apply(connection.dataSource()).orElse(null))
                .withHosts(connection.hosts().stream().map(HostPorts::format).toList())
                .withBean(connection.dataSource())
                .withPool(connection.poolName());
        return new DeclaredSystem(key, details);
    }

    /** Boot names an embedded database with a generated UUID, which is no name of the app's. */
    private static @Nullable String namedDatabase(@Nullable String database) {
        return database == null || DbSpans.isGeneratedDatabaseName(database) ? null : database;
    }
}
