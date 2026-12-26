/**
 * The display name of a data store or database system as the API records it (`db.system`), so
 * the trace's command counts and a span's hover and details name a system the same way.
 *
 * The systems Spring Boot supports, each under both OpenTelemetry spellings and Peekaboot's own
 * product name: the data stores of https://docs.spring.io/spring-boot/reference/data/nosql.html
 * but LDAP, which has no OpenTelemetry db.system value, and the databases of DatabaseDriver,
 * https://github.com/spring-projects/spring-boot/blob/main/module/spring-boot-jdbc/src/main/java/org/springframework/boot/jdbc/DatabaseDriver.java.
 * Anything else shows as the API names it.
 */
const SYSTEM_NAMES = {
    redis: 'Redis',
    mongodb: 'MongoDB',
    neo4j: 'Neo4j',
    elasticsearch: 'Elasticsearch',
    cassandra: 'Cassandra',
    couchbase: 'Couchbase',
    mysql: 'MySQL',
    postgresql: 'PostgreSQL',
    mariadb: 'MariaDB',
    h2: 'H2',
    h2database: 'H2',
    hsqldb: 'HSQLDB',
    derby: 'Derby',
    sqlite: 'SQLite',
    oracle: 'Oracle',
    'oracle.db': 'Oracle',
    mssql: 'SQL Server',
    sqlserver: 'SQL Server',
    'microsoft.sql_server': 'SQL Server',
    db2: 'DB2',
    'ibm.db2': 'DB2',
    firebird: 'Firebird',
    firebirdsql: 'Firebird',
    informix: 'Informix',
    'ibm.informix': 'Informix',
    teradata: 'Teradata',
    clickhouse: 'ClickHouse',
    redshift: 'Redshift',
    'aws.redshift': 'Redshift',
    hanadb: 'SAP HANA',
    'sap.hana': 'SAP HANA'
};

/** The display name of `system`, matched in any letter case; an unknown system shows as given. */
export function systemName(system) {
    const key = system.toLowerCase();
    return Object.hasOwn(SYSTEM_NAMES, key) ? SYSTEM_NAMES[key] : system;
}
