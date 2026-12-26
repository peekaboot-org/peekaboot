import assert from 'node:assert/strict';
import test from 'node:test';

import {CALL_TYPES} from '../../main/resources/META-INF/peekaboot/ui/shared/call-types.js';
import {formatTypes, parseTypes} from '../../main/resources/META-INF/peekaboot/ui/shared/call-type-param.js';

const present = new Set(['INCOMING', 'SQL', 'DATA_STORE']);
const ALL_IDS = new Set(CALL_TYPES.map(type => type.id));

test('parseTypes drops unknown, duplicate and absent values', () => {
    assert.deepEqual([...parseTypes('SQL,SOMETHING_NEW,SQL,MESSAGING,DATA_STORE', present)], ['SQL', 'DATA_STORE']);
    assert.equal(parseTypes(undefined, present).size, 0);
    assert.equal(parseTypes('', present).size, 0);
    assert.equal(parseTypes('toString,__proto__', present).size, 0);
});

test('formatTypes uses legend order', () => {
    assert.equal(formatTypes(new Set(['DATA_STORE', 'INCOMING', 'SQL'])), 'INCOMING,SQL,DATA_STORE');
    assert.equal(formatTypes(new Set()), '');
});

test('a Traces link names its call types by the ids the legend has, and a stale one selects nothing', () => {
    assert.equal(formatTypes(parseTypes('DATA_STORE,SQL,SOMETHING_NEW,SQL', ALL_IDS)), 'SQL,DATA_STORE');
    assert.equal(parseTypes('', ALL_IDS).size, 0);
    assert.equal(parseTypes('constructor', ALL_IDS).size, 0);
});
