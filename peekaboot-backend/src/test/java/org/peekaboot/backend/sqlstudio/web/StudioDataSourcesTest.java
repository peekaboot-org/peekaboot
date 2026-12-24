package org.peekaboot.backend.sqlstudio.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import org.h2.jdbcx.JdbcDataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.datasource.IdleLevel;
import org.peekaboot.backend.datasource.PoolState;
import org.peekaboot.backend.sqlstudio.web.StudioDataSource.Explain;
import org.springframework.jdbc.datasource.DelegatingDataSource;

class StudioDataSourcesTest {

    @ParameterizedTest
    @CsvSource(
            nullValues = "null",
            value = {
                "jdbc:postgresql://localhost/orders,         POSTGRESQL, TREE, true,  true",
                "jdbc:mysql://localhost/orders,              MYSQL,      TREE, true,  false",
                "jdbc:mariadb://localhost/orders,            MARIADB,    RAW,  false, false",
                "jdbc:h2:mem:orders,                         H2,         RAW,  false, true",
                "jdbc:sqlserver://localhost,                 SQLSERVER,  NONE, false, false",
                "jdbc:oracle:thin:@localhost:1521/orders,    ORACLE,     NONE, false, false",
                "jdbc:sqlite:orders.db,                      SQLITE,     NONE, false, false",
                "jdbc:p6spy:postgresql://localhost/orders,   null,       RAW,  true,  true",
                "null,                                       null,       RAW,  true,  true"
            })
    void theUrlTellsWhatCanBeExplained(
            @Nullable String url, @Nullable String product, Explain explain, boolean timings, boolean explainsChanges) {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl(url);
            pool.setPoolName("orders-db");
            pool.setMaximumPoolSize(4);

            assertThat(new StudioDataSources(Map.of("orders", pool), new HikariPoolInfo()).describe())
                    .containsExactly(new StudioDataSource(
                            "orders",
                            "orders-db",
                            product,
                            explain,
                            timings,
                            explainsChanges,
                            product != null,
                            new PoolState(0, 0, 0, 0, 4, true, IdleLevel.LOW)));
            assertThat(pool.isRunning()).as("nothing was borrowed").isFalse();
        }
    }

    /** What its database can do is for the server to say, once it is connected. */
    @Test
    void aDataSourceThatIsNoHikariPoolIsOfferedEverything() {
        StudioDataSource unknown = new StudioDataSource("orders", null, null, Explain.RAW, true, true, false, null);
        DataSource other = new DelegatingDataSource(new JdbcDataSource());

        assertThat(new StudioDataSources(Map.of("orders", other), new HikariPoolInfo()).describe())
                .containsExactly(unknown);
        assertThat(new StudioDataSources(Map.of("orders", other), null).describe())
                .containsExactly(unknown);
    }

    /** {@code JVM} stands for this JVM's zone. Whatever may name another zone, or hide one, counts as one. */
    @ParameterizedTest
    @CsvSource({
        "jdbc:mysql://db/orders,                                             true",
        "jdbc:mysql://db/orders?useSSL=false&note=50%25,                     true",
        "jdbc:mysql://db/orders?user=app&password=secret,                    true",
        "jdbc:mysql://db/orders?connectionTimeZone=LOCAL,                    true",
        "jdbc:mysql://db/orders?serverTimezone=JVM,                          true",
        "jdbc:mysql://db/orders?connectionTimeZone=LOCAL&forceConnectionTimeZoneToSession=true, true",
        "jdbc:mysql://db/orders?serverTimezone=GMT%2B8,                      false",
        "jdbc:mysql://db/orders?connectionTimeZone=America%2FNew_York,       false",
        "jdbc:mysql://db/orders?connectionTimeZone=SERVER,                   false",
        "jdbc:mysql://db/orders?CONNECTIONTIMEZONE=UTC,                      false",
        "jdbc:mysql://db/orders?connection%54imeZone=UTC,                    false",
        "jdbc:mysql://db/orders?serverTimezone=JVM&connectionTimeZone=UTC,   false",
        "jdbc:mysql://db/orders?user=app&serverTimezone=UTC,                 false",
        "'jdbc:mysql://(host=db,serverTimezone=UTC)/orders',                 false",
        "jdbc:mysql://db/orders?note=50%,                                    false",
        "jdbc:mysql://db/orders?propertiesTransform=com.example.Zones,       false",
        "jdbc:mariadb://db/orders,                                           true",
        "jdbc:mariadb://db/orders?timezone=UTC,                              false",
        "jdbc:mariadb://db/orders?connectionTimeZone=UTC,                    false",
        "jdbc:p6spy:mysql://db/orders,                                       false"
    })
    void theUrlTellsWhetherTheDriverKeepsTheClockOfTheJvm(String url, boolean kept) {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl(url.replace("JVM", TimeZone.getDefault().getID()));

            assertThat(keepsJvmClock(pool)).isEqualTo(kept);
            assertThat(keepsJvmClock(new DelegatingDataSource(pool))).isEqualTo(kept);
        }
    }

    @Test
    void aZoneInThePoolsDataSourcePropertiesCountsToo() {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl("jdbc:mysql://db/orders");
            pool.addDataSourceProperty("cachePrepStmts", true);
            assertThat(keepsJvmClock(pool)).isTrue();

            pool.addDataSourceProperty("connectionTimeZone", "LOCAL");
            assertThat(keepsJvmClock(pool)).isTrue();

            pool.addDataSourceProperty("serverTimezone", "America/New_York");
            assertThat(keepsJvmClock(pool)).isFalse();
        }
    }

    /** Hikari then ignores the URL, which may name another database. */
    @Test
    void aPoolThatConnectsThroughADataSourceIsOfNoKnownProduct() {
        try (HikariDataSource byObject = new HikariDataSource();
                HikariDataSource byClass = new HikariDataSource()) {
            byObject.setJdbcUrl("jdbc:mysql://db/orders");
            byObject.setDataSource(new JdbcDataSource());
            byClass.setJdbcUrl("jdbc:mysql://db/orders");
            byClass.setDataSourceClassName(JdbcDataSource.class.getName());
            StudioDataSources sources =
                    new StudioDataSources(Map.of("byObject", byObject, "byClass", byClass), new HikariPoolInfo());

            assertThat(sources.productOf(byObject)).isEqualTo(DatabaseProduct.UNKNOWN);
            assertThat(sources.productOf(new DelegatingDataSource(byObject))).isEqualTo(DatabaseProduct.UNKNOWN);
            assertThat(sources.productOf(byClass)).isEqualTo(DatabaseProduct.UNKNOWN);
            assertThat(sources.describe()).extracting(StudioDataSource::product).containsOnlyNulls();
        }
    }

    /** Hikari then ignores the URL. */
    @Test
    void aPoolThatConnectsThroughADataSourceMayUseAnotherZone() {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setJdbcUrl("jdbc:mysql://db/orders");
            pool.setDataSource(new JdbcDataSource());

            assertThat(keepsJvmClock(pool)).isFalse();
        }
    }

    private static boolean keepsJvmClock(DataSource dataSource) {
        return new StudioDataSources(Map.of("orders", dataSource), new HikariPoolInfo())
                .describe()
                .getFirst()
                .keepsJvmClock();
    }

    @Test
    void findsADataSourceByItsBeanName() {
        DataSource orders = new JdbcDataSource();
        DataSource inventory = new JdbcDataSource();
        Map<String, DataSource> beans = new LinkedHashMap<>();
        beans.put("orders", orders);
        beans.put("inventory", inventory);
        StudioDataSources dataSources = new StudioDataSources(beans, null);

        assertThat(dataSources.describe().stream().map(StudioDataSource::name))
                .isEqualTo(List.of("orders", "inventory"));
        assertThat(dataSources.named("inventory")).containsSame(inventory);
        assertThat(dataSources.named("Orders")).isEmpty();
    }
}
