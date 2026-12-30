package org.peekaboot.backend.systems.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.domain.health.DataSourceConnection;
import org.peekaboot.backend.domain.health.HealthConnection;
import org.peekaboot.backend.domain.health.HealthConnection.Host;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.SystemKey;

class SqlSystemsTest {

    private final Map<String, HealthConnection> connections = new LinkedHashMap<>();
    private final Map<String, DataSource> dataSources = new LinkedHashMap<>();

    private final HealthConnectionSource dbSource = new HealthConnectionSource() {
        @Override
        public String component() {
            return "db";
        }

        @Override
        public Map<String, HealthConnection> connections() {
            return connections;
        }
    };

    private List<DeclaredSystem> read() {
        HikariPoolInfo hikari = new HikariPoolInfo();
        return new SqlSystems(
                        () -> List.of(dbSource),
                        bean -> Optional.ofNullable(dataSources.get(bean)).flatMap(hikari::schemaOf))
                .read();
    }

    @Test
    void aNamedPoolIsKeyedByItsPool() {
        connections.put(
                "dataSource",
                new DataSourceConnection(
                        "dataSource", "orders-db", "POSTGRESQL", List.of(new Host("db", 5432)), "orders", null));

        assertThat(read()).singleElement().satisfies(declared -> {
            assertThat(declared.key()).isEqualTo(SystemKey.sqlPool("orders-db"));
            assertThat(declared.details().pool()).isEqualTo("orders-db");
            assertThat(declared.details().bean()).isEqualTo("dataSource");
            assertThat(declared.details().product()).isEqualTo("PostgreSQL");
            assertThat(declared.details().database()).isEqualTo("orders");
            assertThat(declared.details().hosts()).containsExactly("db:5432");
        });
    }

    @Test
    void aGeneratedDatabaseNameIsNoDatabase() {
        connections.put(
                "dataSource",
                new DataSourceConnection(
                        "dataSource", null, "H2", List.of(), "2a1f6a1e-5a11-4c5e-9e3e-0d4f2b6a7c11", null));

        assertThat(read())
                .singleElement()
                .satisfies(declared -> assertThat(declared.details().database()).isNull());
    }

    @Test
    void anUnnamedPoolIsKeyedByItsBean() {
        connections.put(
                "inventoryDataSource",
                new DataSourceConnection(
                        "inventoryDataSource", null, "MYSQL", List.of(new Host("localhost", null)), "inventory", null));

        assertThat(read()).singleElement().satisfies(declared -> {
            assertThat(declared.key()).isEqualTo(SystemKey.sqlBean("inventoryDataSource"));
            assertThat(declared.details().pool()).isNull();
            assertThat(declared.details().bean()).isEqualTo("inventoryDataSource");
            assertThat(declared.details().hosts()).containsExactly("localhost");
        });
    }

    @Test
    void theSchemaComesFromTheHikariPool() {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setSchema("sales");
            dataSources.put("dataSource", pool);
            connections.put(
                    "dataSource",
                    new DataSourceConnection("dataSource", null, "POSTGRESQL", List.of(), "orders", null));

            assertThat(read())
                    .singleElement()
                    .satisfies(
                            declared -> assertThat(declared.details().schema()).isEqualTo("sales"));
        }
    }

    @Test
    void aPoolWithoutASchemaHasNone() {
        try (HikariDataSource pool = new HikariDataSource()) {
            dataSources.put("dataSource", pool);
            connections.put(
                    "dataSource",
                    new DataSourceConnection("dataSource", null, "POSTGRESQL", List.of(), "orders", null));

            assertThat(read())
                    .singleElement()
                    .satisfies(
                            declared -> assertThat(declared.details().schema()).isNull());
        }
    }

    @Test
    void onlyTheDbComponentDeclaresDataSources() {
        HealthConnectionSource redis = new HealthConnectionSource() {
            @Override
            public String component() {
                return "redis";
            }

            @Override
            public Map<String, HealthConnection> connections() {
                return Map.of("x", new DataSourceConnection("x", null, "POSTGRESQL", List.of(), "elsewhere", null));
            }
        };

        assertThat(new SqlSystems(() -> List.of(redis), bean -> Optional.empty()).read())
                .isEmpty();
    }
}
