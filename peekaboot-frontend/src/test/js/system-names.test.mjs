import assert from 'node:assert/strict';
import test from 'node:test';

import {systemName} from '../../main/resources/META-INF/peekaboot/ui/shared/system-names.js';

test('every known data store and database has its display name', () => {
    const names = {
        redis: 'Redis', mongodb: 'MongoDB', neo4j: 'Neo4j', elasticsearch: 'Elasticsearch',
        cassandra: 'Cassandra', couchbase: 'Couchbase',
        mysql: 'MySQL', postgresql: 'PostgreSQL', mariadb: 'MariaDB', h2: 'H2', hsqldb: 'HSQLDB',
        derby: 'Derby', sqlite: 'SQLite', oracle: 'Oracle', mssql: 'SQL Server', db2: 'DB2',
        firebird: 'Firebird', informix: 'Informix', teradata: 'Teradata', clickhouse: 'ClickHouse',
        redshift: 'Redshift', hanadb: 'SAP HANA'
    };
    for (const [system, name] of Object.entries(names)) {
        assert.equal(systemName(system), name);
    }
});

test('a system is matched in any letter case', () => {
    assert.equal(systemName('MySQL'), 'MySQL');
    assert.equal(systemName('REDIS'), 'Redis');
});

test('a system has one display name under both OpenTelemetry spellings', () => {
    const spellings = {
        'microsoft.sql_server': 'SQL Server', 'oracle.db': 'Oracle', 'ibm.db2': 'DB2',
        h2database: 'H2', firebirdsql: 'Firebird', 'ibm.informix': 'Informix',
        'aws.redshift': 'Redshift', 'sap.hana': 'SAP HANA'
    };
    for (const [system, name] of Object.entries(spellings)) {
        assert.equal(systemName(system), name);
    }
});

test('every product Peekaboot names a data source by has its display name', () => {
    const products = {
        MYSQL: 'MySQL', MARIADB: 'MariaDB', POSTGRESQL: 'PostgreSQL', ORACLE: 'Oracle',
        SQLSERVER: 'SQL Server', H2: 'H2', HSQLDB: 'HSQLDB', DERBY: 'Derby', SQLITE: 'SQLite'
    };
    for (const [product, name] of Object.entries(products)) {
        assert.equal(systemName(product), name);
    }
});

test('a system from the data source product name matches the one from the span', () => {
    assert.equal(systemName('POSTGRESQL'), systemName('postgresql'));
    assert.equal(systemName('POSTGRESQL'), 'PostgreSQL');
    assert.equal(systemName('H2'), systemName('h2'));
});

test('an unknown system shows as the API names it', () => {
    assert.equal(systemName('riak'), 'riak');
    assert.equal(systemName('toString'), 'toString');
});
