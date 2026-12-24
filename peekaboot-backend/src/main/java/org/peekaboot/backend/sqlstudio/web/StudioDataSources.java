package org.peekaboot.backend.sqlstudio.web;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Function;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import net.osslabz.jdbc.JdbcUrlParser;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.datasource.HikariPoolInfo;

/** The application's data sources by bean name. Describing them never opens a connection. */
public final class StudioDataSources {

    private final Map<String, DataSource> dataSources;
    private final @Nullable HikariPoolInfo hikari;

    /** {@code hikari} is null where the application has no Hikari on its class path. */
    public StudioDataSources(Map<String, DataSource> dataSources, @Nullable HikariPoolInfo hikari) {
        this.dataSources = dataSources;
        this.hikari = hikari;
    }

    List<StudioDataSource> describe() {
        return dataSources.entrySet().stream()
                .map(entry -> describe(entry.getKey(), entry.getValue()))
                .toList();
    }

    Optional<DataSource> named(String name) {
        return Optional.ofNullable(dataSources.get(name));
    }

    /** Unknown as well for a name that is no data source. */
    DatabaseProduct productOf(@Nullable String name) {
        DataSource named = name == null ? null : dataSources.get(name);
        return named == null ? DatabaseProduct.UNKNOWN : productOf(named);
    }

    /** Unknown where the pool does not say it. Opens no connection. */
    public DatabaseProduct productOf(DataSource dataSource) {
        return urlInUse(dataSource).map(JdbcUrlParser::detectDatabaseProduct).orElse(DatabaseProduct.UNKNOWN);
    }

    /** Hikari ignores its JDBC URL where it was given a DataSource, and has no driver properties then. */
    private Optional<String> urlInUse(DataSource dataSource) {
        return fromPool(info -> info.driverPropertiesOf(dataSource))
                .flatMap(_ -> fromPool(info -> info.jdbcUrlOf(dataSource)));
    }

    private boolean keepsJvmClock(DataSource dataSource) {
        Optional<String> jdbcUrl = urlInUse(dataSource);
        Optional<Properties> properties = fromPool(info -> info.driverPropertiesOf(dataSource));
        return jdbcUrl.isPresent()
                && properties.isPresent()
                && DriverClock.isTheJvms(productOf(dataSource), jdbcUrl.get(), properties.get());
    }

    private StudioDataSource describe(String name, DataSource dataSource) {
        return StudioDataSource.of(
                name,
                fromPool(info -> info.poolNameOf(dataSource)).orElse(null),
                productOf(dataSource),
                keepsJvmClock(dataSource),
                fromPool(info -> info.stateOf(dataSource)).orElse(null));
    }

    private <T> Optional<T> fromPool(Function<HikariPoolInfo, Optional<T>> reading) {
        return Optional.ofNullable(hikari).flatMap(reading);
    }
}
