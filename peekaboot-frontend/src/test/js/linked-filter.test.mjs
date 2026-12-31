import assert from 'node:assert/strict';
import test from 'node:test';

import {linkedFilterFromParams, linkedFilterText} from '../../main/resources/META-INF/peekaboot/ui/shared/linked-filter.js';

const UTC_EN = {locale: 'en-GB', timeZone: 'UTC'};

test('parsing keeps the linked keys and drops empty and unknown values', () => {
    assert.deepEqual(
        linkedFilterFromParams({system: 'orders-db', failedSystem: '', run: '2026-12-30T08:00:00Z', bucket: 'errors', op: 'x'}),
        {system: 'orders-db', run: '2026-12-30T08:00:00Z'});
    assert.deepEqual(linkedFilterFromParams({}), {});
    assert.deepEqual(linkedFilterFromParams(undefined), {});
});

test('parsing accepts the outcome only as ERROR', () => {
    assert.deepEqual(linkedFilterFromParams({outcome: 'ERROR', route: '/orders/{id}'}), {outcome: 'ERROR', route: '/orders/{id}'});
    assert.deepEqual(linkedFilterFromParams({outcome: 'SUCCESS'}), {});
    assert.deepEqual(linkedFilterFromParams({outcome: 'error'}), {});
});

test('the chip names a system, its failed calls and the run', () => {
    assert.equal(linkedFilterText({system: 'orders-db', run: '2026-12-30T08:00:00Z'}, UTC_EN), 'System orders-db, run 30 Dec 2026, 08:00');
    assert.equal(linkedFilterText({failedSystem: 'orders-db', run: '2026-12-30T08:00:00Z'}, UTC_EN),
        'System orders-db, failed calls, run 30 Dec 2026, 08:00');
});

test('a system and its failed calls read as one system', () => {
    assert.equal(linkedFilterText({system: 'orders-db', failedSystem: 'orders-db'}), 'System orders-db, failed calls');
});

test('the chip names a route and failed traces', () => {
    assert.equal(linkedFilterText({route: '/orders/{id}', outcome: 'ERROR'}), 'Route /orders/{id}, failed traces');
});

test('the chip names the broker a message was consumed from', () => {
    assert.equal(linkedFilterText({consumedFrom: 'Kafka'}), 'Consumed from Kafka');
    assert.equal(linkedFilterText({failedConsumedFrom: 'Kafka'}), 'Consumed from Kafka, failed calls');
    assert.equal(linkedFilterText({consumedFrom: 'Kafka', failedConsumedFrom: 'Kafka'}), 'Consumed from Kafka, failed calls');
    assert.deepEqual(linkedFilterFromParams({consumedFrom: 'Kafka', failedConsumedFrom: ''}), {consumedFrom: 'Kafka'});
});
