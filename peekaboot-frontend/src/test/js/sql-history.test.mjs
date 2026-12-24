import assert from 'node:assert/strict';
import test from 'node:test';

import {createHistory} from '../../main/resources/META-INF/peekaboot/ui/dashboard/sql-studio/history.js';

function storage() {
    const held = new Map();
    return {getItem: key => held.get(key) ?? null, setItem: (key, value) => held.set(key, value), held};
}

test('the newest statement comes first and the twenty-first falls out', () => {
    const history = createHistory(() => storage());

    for (let n = 1; n <= 21; n++) history.add(`select ${n}`);

    assert.equal(history.entries().length, 20);
    assert.equal(history.entries()[0], 'select 21');
    assert.equal(history.entries().at(-1), 'select 2');
});

test('a statement run again moves to the top', () => {
    const history = createHistory(() => storage());

    ['select 1', 'select 2', 'select 1'].forEach(history.add);

    assert.deepEqual(history.entries(), ['select 1', 'select 2']);
});

test('the statements survive a reload of the page', () => {
    const session = storage();
    createHistory(() => session).add('select 1');

    assert.deepEqual(createHistory(() => session).entries(), ['select 1']);
});

test('a storage that is blocked, full or holds something else costs the reload alone', () => {
    const blocked = createHistory(() => { throw new Error('SecurityError'); });
    blocked.add('select 1');
    assert.deepEqual(blocked.entries(), ['select 1']);

    const full = {getItem: () => null, setItem: () => { throw new Error('QuotaExceededError'); }};
    const kept = createHistory(() => full);
    kept.add('select 1');
    assert.deepEqual(kept.entries(), ['select 1']);

    ['{', '{"a": 1}', '[1, "select 1"]'].forEach(stored =>
        assert.ok(createHistory(() => ({getItem: () => stored, setItem() {}})).entries().every(sql => typeof sql === 'string')));
});
