import assert from 'node:assert/strict';
import test from 'node:test';

import {CALL_TYPES} from '../../main/resources/META-INF/peekaboot/ui/shared/call-types.js';
import {pressedTypeOf, showPressed, toggled} from '../../main/resources/META-INF/peekaboot/ui/shared/call-type-legend.js';

function chip(callType) {
    const attributes = {};
    return {dataset: {callType}, setAttribute: (name, value) => { attributes[name] = value; }, attributes};
}

test('toggled adds a type that is out and removes one that is in, leaving the original alone', () => {
    const none = new Set();
    const sql = toggled(none, 'SQL');
    const sqlAndStore = toggled(sql, 'DATA_STORE');

    assert.deepEqual([...sql], ['SQL']);
    assert.deepEqual([...sqlAndStore], ['SQL', 'DATA_STORE']);
    assert.deepEqual([...toggled(sqlAndStore, 'SQL')], ['DATA_STORE']);
    assert.equal(none.size, 0);
    assert.equal(sql.size, 1);
});

test('showPressed presses the chips of the selection and releases the rest', () => {
    const chips = CALL_TYPES.map(type => chip(type.id));

    showPressed({querySelectorAll: () => chips}, new Set(['SQL', 'DATA_STORE']));

    assert.deepEqual(
        Object.fromEntries(chips.map(each => [each.dataset.callType, each.attributes['aria-pressed']])),
        {INCOMING: 'false', OUTGOING: 'false', SQL: 'true', DATA_STORE: 'true', MESSAGING: 'false', BACKGROUND: 'false', APP_CODE: 'false'});
});

test('pressedTypeOf names the chip a click hit and nothing for a click beside the chips', () => {
    const hit = {target: {closest: () => chip('MESSAGING')}};
    const missed = {target: {closest: () => null}};

    assert.equal(pressedTypeOf(hit), 'MESSAGING');
    assert.equal(pressedTypeOf(missed), null);
});
