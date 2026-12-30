package org.peekaboot.backend.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class SystemNamesTest {

    @Test
    void everySystemSpringBootSupportsHasItsDisplayName() {
        Map<String, String> names = Map.ofEntries(
                Map.entry("redis", "Redis"),
                Map.entry("mongodb", "MongoDB"),
                Map.entry("neo4j", "Neo4j"),
                Map.entry("elasticsearch", "Elasticsearch"),
                Map.entry("cassandra", "Cassandra"),
                Map.entry("couchbase", "Couchbase"),
                Map.entry("mysql", "MySQL"),
                Map.entry("postgresql", "PostgreSQL"),
                Map.entry("mariadb", "MariaDB"),
                Map.entry("h2", "H2"),
                Map.entry("hsqldb", "HSQLDB"),
                Map.entry("derby", "Derby"),
                Map.entry("sqlite", "SQLite"),
                Map.entry("oracle", "Oracle"),
                Map.entry("mssql", "SQL Server"),
                Map.entry("db2", "DB2"),
                Map.entry("firebird", "Firebird"),
                Map.entry("informix", "Informix"),
                Map.entry("teradata", "Teradata"),
                Map.entry("clickhouse", "ClickHouse"),
                Map.entry("redshift", "Redshift"),
                Map.entry("hanadb", "SAP HANA"));

        names.forEach((system, name) ->
                assertThat(SystemNames.displayName(system)).as(system).isEqualTo(name));
    }

    @Test
    void everyMessagingSystemHasItsDisplayName() {
        assertThat(SystemNames.displayName("kafka")).isEqualTo("Kafka");
        assertThat(SystemNames.displayName("rabbitmq")).isEqualTo("RabbitMQ");
        assertThat(SystemNames.displayName("activemq")).isEqualTo("ActiveMQ");
        assertThat(SystemNames.displayName("pulsar")).isEqualTo("Pulsar");
        assertThat(SystemNames.displayName("jms")).isEqualTo("JMS");
    }

    @Test
    void aSystemIsMatchedInAnyLetterCase() {
        assertThat(SystemNames.displayName("MySQL")).isEqualTo("MySQL");
        assertThat(SystemNames.displayName("REDIS")).isEqualTo("Redis");
        assertThat(SystemNames.displayName("POSTGRESQL")).isEqualTo(SystemNames.displayName("postgresql"));
        assertThat(SystemNames.displayName("H2")).isEqualTo(SystemNames.displayName("h2"));
    }

    @Test
    void aSystemHasOneDisplayNameUnderBothOpenTelemetrySpellings() {
        Map<String, String> spellings = Map.of(
                "microsoft.sql_server", "SQL Server",
                "oracle.db", "Oracle",
                "ibm.db2", "DB2",
                "h2database", "H2",
                "firebirdsql", "Firebird",
                "ibm.informix", "Informix",
                "aws.redshift", "Redshift",
                "sap.hana", "SAP HANA");

        spellings.forEach((system, name) ->
                assertThat(SystemNames.displayName(system)).as(system).isEqualTo(name));
    }

    @Test
    void everyProductPeekabootNamesADataSourceByHasItsDisplayName() {
        Map<String, String> products = Map.of(
                "MYSQL", "MySQL",
                "MARIADB", "MariaDB",
                "POSTGRESQL", "PostgreSQL",
                "ORACLE", "Oracle",
                "SQLSERVER", "SQL Server",
                "H2", "H2",
                "HSQLDB", "HSQLDB",
                "DERBY", "Derby",
                "SQLITE", "SQLite");

        products.forEach((product, name) ->
                assertThat(SystemNames.displayName(product)).as(product).isEqualTo(name));
    }

    @Test
    void anUnknownSystemShowsAsRecorded() {
        assertThat(SystemNames.displayName("FooDB")).isEqualTo("FooDB");
        assertThat(SystemNames.displayName("riak")).isEqualTo("riak");
        assertThat(SystemNames.displayName("toString")).isEqualTo("toString");
    }

    @Test
    void noSystemHasNoDisplayName() {
        assertThat(SystemNames.displayNameOrNull(null)).isNull();
        assertThat(SystemNames.displayNameOrNull("redis")).isEqualTo("Redis");
    }
}
