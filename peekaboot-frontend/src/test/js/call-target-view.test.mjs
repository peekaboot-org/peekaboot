import assert from 'node:assert/strict';
import test from 'node:test';

import {configurationNote, targetRows} from '../../main/resources/META-INF/peekaboot/ui/trace-detail/call-target-view.js';

const fromSpan = value => ({value, origin: 'SPAN'});
const fromConfiguration = value => ({value, origin: 'CONFIGURATION'});

const texts = row => row.parts.map(part => part.text);

test('http rows list the base url, the path and each query parameter in order', () => {
    const rows = targetRows('OUTGOING', {
        method: fromSpan('GET'),
        baseUrl: fromSpan('http://localhost:8081'),
        path: fromSpan('/anything/profiles/7'),
        query: fromSpan([{name: 'email', value: '******@example.com'}, {name: 'page', value: '2'}])
    });

    assert.deepEqual(rows.map(row => row.label), ['Base URL', 'Path', 'Query']);
    assert.deepEqual(texts(rows[0]), ['http://localhost:8081']);
    assert.deepEqual(texts(rows[1]), ['/anything/profiles/7']);
    assert.deepEqual(texts(rows[2]), ['email = ******@example.com', 'page = 2']);
});

test('SQL rows skip null values', () => {
    const rows = targetRows('SQL', {
        system: fromSpan('MySQL'),
        hosts: null,
        database: {value: null, origin: 'SPAN'},
        dataSource: fromConfiguration('inventoryDataSource')
    });

    assert.deepEqual(rows.map(row => row.label), ['System', 'Data source']);
    assert.deepEqual(texts(rows[1]), ['inventoryDataSource']);
});

test('an SQL row lists its hosts as one value', () => {
    const rows = targetRows('SQL', {hosts: fromSpan(['db1:3306', 'db2:3306'])});

    assert.deepEqual(rows.map(row => row.label), ['Host']);
    assert.deepEqual(texts(rows[0]), ['db1:3306, db2:3306']);
});

test('a configuration part carries its origin', () => {
    const rows = targetRows('SQL', {
        system: fromSpan('MySQL'),
        hosts: fromSpan(['localhost:3306']),
        database: fromSpan('test'),
        dataSource: fromConfiguration('inventoryDataSource')
    });

    const origins = Object.fromEntries(rows.map(row => [row.label, row.parts.map(part => part.origin)]));
    assert.deepEqual(origins, {
        System: ['SPAN'], Host: ['SPAN'], Database: ['SPAN'], 'Data source': ['CONFIGURATION']
    });
});

test('a data store row names the system, the host and the database index', () => {
    const rows = targetRows('DATA_STORE', {
        system: fromSpan('Redis'), hosts: fromSpan(['localhost:6379']), database: fromConfiguration(2)
    });

    assert.deepEqual(rows.map(row => row.label), ['System', 'Host', 'Database index']);
    assert.deepEqual(texts(rows[0]), ['Redis']);
    assert.deepEqual(texts(rows[2]), ['2']);
    assert.deepEqual(rows[2].parts.map(part => part.origin), ['CONFIGURATION']);
});

test('index zero is a value, not a missing one', () => {
    const rows = targetRows('DATA_STORE', {system: null, hosts: null, database: fromConfiguration(0)});

    assert.deepEqual(texts(rows[0]), ['0']);
});

test('no call gives no rows', () => {
    assert.deepEqual(targetRows('SQL', null), []);
    assert.deepEqual(targetRows('APP_CODE', null), []);
    assert.deepEqual(targetRows('INCOMING', undefined), []);
});

test('a call type with no target shape gives no rows', () => {
    assert.deepEqual(targetRows('SOMETHING_NEW', {anything: fromSpan('x')}), []);
});

test('an empty query gives no row', () => {
    assert.deepEqual(targetRows('OUTGOING', {path: fromSpan('/p'), query: fromSpan([])}).map(row => row.label), ['Path']);
});

test('messaging direction reads Sends or Receives', () => {
    const sends = targetRows('MESSAGING', {destination: fromSpan('orders.placed'), direction: fromSpan('SEND')});
    const receives = targetRows('MESSAGING', {destination: fromSpan('orders.placed'), direction: fromSpan('RECEIVE')});

    assert.deepEqual(sends.map(row => row.label), ['Destination', 'Direction']);
    assert.deepEqual(texts(sends[1]), ['Sends']);
    assert.deepEqual(texts(receives[1]), ['Receives']);
});

test('the configuration note says where a data store and an SQL value came from', () => {
    assert.equal(configurationNote('SQL'), 'Not recorded on the span; Peekaboot matched it to the configured data source.');
    assert.equal(configurationNote('DATA_STORE'),
        "Not recorded on the span; Peekaboot read it from the application's Redis configuration.");
});
