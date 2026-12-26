import assert from 'node:assert/strict';
import test from 'node:test';

import {rowStates} from '../../main/resources/META-INF/peekaboot/ui/trace-detail/call-type-filter.js';

function span(spanId, callType, ...children) {
    return {spanId, callType, children};
}

function statesOf(tops, ...selected) {
    return Object.fromEntries(rowStates(tops, new Set(selected)));
}

test('no selection matches every span', () => {
    const tree = span('a', 'INCOMING', span('b', 'SQL'));

    assert.deepEqual(statesOf([tree]), {a: 'match', b: 'match'});
});

test('ancestors of a match are context', () => {
    const tree = span('a', 'INCOMING', span('b', 'APP_CODE', span('c', 'SQL')));

    assert.deepEqual(statesOf([tree], 'SQL'), {a: 'context', b: 'context', c: 'match'});
});

test('siblings and unrelated spans are hidden', () => {
    const tree = span('a', 'INCOMING',
        span('b', 'APP_CODE', span('c', 'SQL')),
        span('d', 'APP_CODE', span('e', 'DATA_STORE')),
        span('f', 'DATA_STORE'));

    assert.deepEqual(statesOf([tree], 'SQL'),
        {a: 'context', b: 'context', c: 'match', d: 'hidden', e: 'hidden', f: 'hidden'});
});

test('a match inside a context ancestor stays a match', () => {
    const tree = span('a', 'INCOMING', span('b', 'APP_CODE', span('c', 'DATA_STORE')), span('d', 'SQL'));

    assert.deepEqual(statesOf([tree], 'DATA_STORE'), {a: 'context', b: 'context', c: 'match', d: 'hidden'});
});

test('a span that is both ancestor and match is a match', () => {
    const tree = span('a', 'INCOMING', span('b', 'SQL', span('c', 'SQL')));

    assert.deepEqual(statesOf([tree], 'SQL'), {a: 'context', b: 'match', c: 'match'});
});

test('the head of an async subtree is context when a child matches', () => {
    const tree = span('a', 'INCOMING', {...span('b', 'BACKGROUND', span('c', 'SQL')), asyncEntry: true});

    assert.deepEqual(statesOf([tree], 'SQL'), {a: 'context', b: 'context', c: 'match'});
});

test('every top of a trace without a root is judged on its own', () => {
    assert.deepEqual(statesOf([span('a', 'SQL'), span('b', 'DATA_STORE')], 'SQL'), {a: 'match', b: 'hidden'});
});
