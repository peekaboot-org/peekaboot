import assert from 'node:assert/strict';
import test from 'node:test';

import {
    DEFAULT_WINDOW,
    SYSTEM_KINDS,
    callerText,
    externalClientsText,
    incomingRows,
    moreCallersText,
    outgoingRow,
    refetchDelay,
    requestedRun,
    runChoices,
    runToKeep,
    stateFromUrl,
    tracesHash,
    trafficText,
    windowLabel
} from '../../main/resources/META-INF/peekaboot/ui/dashboard/tabs/systems-model.js';

const EN = {locale: 'en-GB'};

const TRAFFIC = {calls: 1380, errors: 3, p95Ms: 180, storedTraces: 12, traces: {}, failedTraces: {}};

function system(overrides) {
    return {
        name: 'orders-db',
        kind: 'SQL',
        namedFrom: 'POOL',
        details: {product: 'PostgreSQL', database: 'sample', schema: null, hosts: ['127.0.0.1:5432'], baseUrl: null, configKey: null, clusterId: null, bootstrapServers: []},
        idle: false,
        callsTraced: true,
        topics: [],
        traffic: TRAFFIC,
        ...overrides
    };
}

test('a link carries the API parameters as the Traces tab names them', () => {
    assert.equal(tracesHash({rootActionType: 'HTTP_REQUEST', run: '2026-12-30T08:00:00Z'}),
        '#traces?type=HTTP_REQUEST&run=2026-12-30T08%3A00%3A00Z');
});

test('a link renames the call type and root operation and passes every other key through', () => {
    assert.equal(tracesHash({callType: 'SQL', rootOperation: 'GET /x', system: 'orders-db', failedSystem: 'orders-db', route: '/a/{id}', outcome: 'ERROR'}),
        '#traces?calls=SQL&op=GET+%2Fx&system=orders-db&failedSystem=orders-db&route=%2Fa%2F%7Bid%7D&outcome=ERROR');
});

test('a shared address shows raw', () => {
    assert.equal(callerText({address: '203.0.113.7', via: null, names: [], shared: true, namesPending: false, calls: 9}),
        '203.0.113.7 (shared address)');
});

test('a resolved caller shows its first name and how many more it has', () => {
    const row = {address: '127.0.0.1', via: null, shared: false, namesPending: false, calls: 9};
    assert.equal(callerText({...row, names: ['localhost']}), '127.0.0.1 → localhost');
    assert.equal(callerText({...row, names: ['localhost', 'loopback']}), '127.0.0.1 → localhost (+1)');
});

test('a caller whose names are still being looked up shows its address and a pending mark', () => {
    assert.equal(callerText({address: '10.0.4.17', via: null, names: [], shared: false, namesPending: true, calls: 2}), '10.0.4.17 …');
    assert.equal(callerText({address: '10.0.4.17', via: null, names: [], shared: false, namesPending: false, calls: 2}), '10.0.4.17');
});

test('a caller reached through a proxy says via', () => {
    assert.equal(callerText({address: '198.51.100.4', via: '127.0.0.1', names: [], shared: false, namesPending: false, calls: 1}),
        '198.51.100.4 via 127.0.0.1');
});

test('external clients are the calls with no recorded address', () => {
    assert.equal(externalClientsText({externalCalls: 4}, EN), 'External clients · 4 calls');
    assert.equal(externalClientsText({externalCalls: 1}, EN), 'External clients · 1 call');
    assert.equal(externalClientsText({externalCalls: 0}, EN), null);
});

test('callers past the listed ones say how many and how many calls', () => {
    assert.equal(moreCallersText({more: 40, moreCalls: 1200}, EN), '40 more · 1,200 calls');
    assert.equal(moreCallersText({more: 0, moreCalls: 0}, EN), null);
});

test('names pending refetch every two seconds ten times', () => {
    const pending = {namesPending: true};
    assert.equal(refetchDelay(pending, 0), 2000);
    assert.equal(refetchDelay(pending, 9), 2000);
    assert.equal(refetchDelay(pending, 10), null);
    assert.equal(refetchDelay({namesPending: false}, 0), null);
    assert.equal(refetchDelay(null, 0), null);
});

test('a traffic block reads as numbers, a p95 and the stored traces behind them', () => {
    assert.deepEqual(trafficText(TRAFFIC, {...EN, complete: true}),
        {calls: '1,380', errors: '3', p95: '180ms', stored: 'in 12 stored traces', countsNote: null});
    assert.equal(trafficText({...TRAFFIC, p95Ms: null, storedTraces: 1}, EN).p95, '–');
    assert.equal(trafficText({...TRAFFIC, storedTraces: 1}, EN).stored, 'in 1 stored trace');
});

test('an ended run says its numbers come from stored traces', () => {
    assert.match(trafficText(TRAFFIC, {...EN, complete: false}).countsNote, /stored traces/);
});

test('every backend system kind has a label and a call type icon', () => {
    assert.deepEqual(SYSTEM_KINDS.map(kind => kind.id), ['SQL', 'DATA_STORE', 'MESSAGING', 'HTTP', 'MAIL']);
    assert.ok(SYSTEM_KINDS.every(kind => kind.label && kind.callType));
});

test('an outgoing row names its kind, what it was named from and its details', () => {
    const row = outgoingRow(system({}));
    assert.equal(row.kind.id, 'SQL');
    assert.equal(row.namedFrom, 'pool');
    assert.deepEqual(row.details, ['PostgreSQL', 'sample', '127.0.0.1:5432']);
    assert.equal(row.unused, null);
});

test('a Kafka row says where its brokers are and which cluster they form', () => {
    const row = outgoingRow(system({
        kind: 'MESSAGING',
        details: {...system({}).details, product: 'Kafka', database: null, hosts: [], clusterId: 'abc123', bootstrapServers: ['broker-a:9092', 'broker-b:9092']}
    }));
    assert.deepEqual(row.details, ['Kafka', 'broker-a:9092', 'broker-b:9092', 'cluster abc123']);
});

const RUNNING = '2026-12-30T10:00:00Z';
const ENDED = '2026-12-30T08:00:00Z';

test('the run picker lists the running app first, then the ended runs', () => {
    assert.deepEqual(runChoices({running: true, run: RUNNING, runs: [RUNNING, ENDED]}),
        [{value: RUNNING, instant: RUNNING}, {value: ENDED, instant: ENDED}]);
});

test('a running app whose start is unknown is a choice of its own, ahead of the ended runs', () => {
    assert.deepEqual(runChoices({running: true, run: null, runs: [ENDED]}),
        [{value: '', instant: null}, {value: ENDED, instant: ENDED}]);
});

test('an ended run in view adds no choice', () => {
    assert.deepEqual(runChoices({running: false, run: ENDED, runs: [RUNNING, ENDED]}),
        [{value: RUNNING, instant: RUNNING}, {value: ENDED, instant: ENDED}]);
});

test('the running app is asked for without a name and an ended run by its start', () => {
    assert.equal(requestedRun('', RUNNING), null);
    assert.equal(requestedRun(RUNNING, RUNNING), null);
    assert.equal(requestedRun(ENDED, RUNNING), ENDED);
});

test('with no known running start the newest ended run is asked for by name', () => {
    assert.equal(requestedRun(ENDED, null), ENDED);
});

test('a running answer unpins the run that was asked for by name', () => {
    assert.equal(runToKeep(RUNNING, {running: true, run: RUNNING}), null);
});

test('an ended answer keeps the run that was asked for', () => {
    assert.equal(runToKeep(ENDED, {running: false, run: ENDED}), ENDED);
});

test('an outgoing row lists the topics it sent to', () => {
    const row = outgoingRow(system({kind: 'MESSAGING', topics: ['orders.placed', 'returns']}));
    assert.deepEqual(row.topics, ['orders.placed', 'returns']);
});

test('an idle system says so and a mail server says its calls are not traced', () => {
    assert.equal(outgoingRow(system({idle: true, traffic: {...TRAFFIC, calls: 0}})).unused, 'idle');
    assert.equal(outgoingRow(system({kind: 'MAIL', callsTraced: false, traffic: {...TRAFFIC, calls: 0}})).unused, 'no traced calls');
});

test('the incoming rows are the HTTP API, each broker and the scheduled tasks', () => {
    const rows = incomingRows({
        http: {traffic: TRAFFIC, routeCount: 12, topRoutes: [], callers: {}},
        brokers: [{system: 'Kafka', topics: ['orders.placed'], traffic: TRAFFIC}],
        scheduled: {traffic: TRAFFIC}
    });
    assert.deepEqual(rows.map(row => [row.kind.label, row.name]),
        [['HTTP API', '12 routes'], ['Messaging', 'Kafka'], ['Scheduled', 'Scheduled tasks']]);
    assert.deepEqual(incomingRows({http: null, brokers: [], scheduled: null}), []);
});

test('the window picker names each window the API offers', () => {
    assert.equal(windowLabel('15m'), 'last 15 min');
    assert.equal(windowLabel('24h'), 'last 24 hours');
    assert.equal(windowLabel('run'), 'this run');
});

test('the URL gives the run and window it names', () => {
    assert.deepEqual(stateFromUrl({run: '2026-12-30T08:00:00Z', window: '24h'}), {run: '2026-12-30T08:00:00Z', window: '24h'});
});

test('a malformed run or an unknown window falls back to the current run and the default window', () => {
    assert.deepEqual(stateFromUrl({run: 'yesterday', window: '7d'}), {run: null, window: DEFAULT_WINDOW});
    assert.deepEqual(stateFromUrl({}), {run: null, window: DEFAULT_WINDOW});
    assert.deepEqual(stateFromUrl(undefined), {run: null, window: DEFAULT_WINDOW});
});
