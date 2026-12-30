package org.peekaboot.backend.analysis;

import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The display name of a data store, database or messaging system as the instrumentation records it
 * ({@code db.system}, {@code messaging.system}), so the API names a system the same way everywhere.
 *
 * <p>The systems Spring Boot supports, each under both OpenTelemetry spellings and Peekaboot's own product
 * name: the data stores of <a href="https://docs.spring.io/spring-boot/reference/data/nosql.html">the NoSQL
 * chapter</a> but LDAP, which has no OpenTelemetry {@code db.system} value, the databases of Boot's
 * {@code DatabaseDriver}, and the messaging systems. Anything else keeps the name it was recorded under.
 */
public final class SystemNames {

    private static final Map<String, String> DISPLAY_NAMES = Map.ofEntries(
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
            Map.entry("h2database", "H2"),
            Map.entry("hsqldb", "HSQLDB"),
            Map.entry("derby", "Derby"),
            Map.entry("sqlite", "SQLite"),
            Map.entry("oracle", "Oracle"),
            Map.entry("oracle.db", "Oracle"),
            Map.entry("mssql", "SQL Server"),
            Map.entry("sqlserver", "SQL Server"),
            Map.entry("microsoft.sql_server", "SQL Server"),
            Map.entry("db2", "DB2"),
            Map.entry("ibm.db2", "DB2"),
            Map.entry("firebird", "Firebird"),
            Map.entry("firebirdsql", "Firebird"),
            Map.entry("informix", "Informix"),
            Map.entry("ibm.informix", "Informix"),
            Map.entry("teradata", "Teradata"),
            Map.entry("clickhouse", "ClickHouse"),
            Map.entry("redshift", "Redshift"),
            Map.entry("aws.redshift", "Redshift"),
            Map.entry("hanadb", "SAP HANA"),
            Map.entry("sap.hana", "SAP HANA"),
            Map.entry("kafka", "Kafka"),
            Map.entry("rabbitmq", "RabbitMQ"),
            Map.entry("activemq", "ActiveMQ"),
            Map.entry("pulsar", "Pulsar"),
            Map.entry("jms", "JMS"));

    private SystemNames() {}

    /** The display name of {@code system}, matched in any letter case; an unknown system comes back unchanged. */
    public static String displayName(String system) {
        return DISPLAY_NAMES.getOrDefault(system.toLowerCase(Locale.ROOT), system);
    }

    /** {@link #displayName} of a system that may be absent. */
    public static @Nullable String displayNameOrNull(@Nullable String system) {
        return system == null ? null : displayName(system);
    }
}
