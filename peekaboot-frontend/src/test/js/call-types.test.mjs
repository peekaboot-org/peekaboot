import assert from 'node:assert/strict';
import test from 'node:test';

import {CALL_TYPES, callTypeOf, cssClass, isDataStoreCall} from '../../main/resources/META-INF/peekaboot/ui/shared/call-types.js';

test('call types are in legend order', () => {
    assert.deepEqual(CALL_TYPES.map(type => type.id),
        ['INCOMING', 'OUTGOING', 'SQL', 'DATA_STORE', 'MESSAGING', 'BACKGROUND', 'APP_CODE']);
    assert.deepEqual(CALL_TYPES.map(type => type.label),
        ['Incoming request', 'Outgoing call', 'SQL', 'Data store', 'Messaging', 'Background', 'App code']);
});

test('an unknown or missing type is app code', () => {
    assert.equal(callTypeOf({callType: 'SQL'}), 'SQL');
    assert.equal(callTypeOf({callType: 'SOMETHING_NEW'}), 'APP_CODE');
    assert.equal(callTypeOf({}), 'APP_CODE');
    assert.equal(callTypeOf({callType: 'toString'}), 'APP_CODE');
});

test('each type has a label and at least one shape', () => {
    for (const type of CALL_TYPES) {
        assert.ok(type.label, `${type.id} has a label`);
        assert.ok(type.shapes.length > 0, `${type.id} has a shape`);
        for (const [tag, attributes] of type.shapes) {
            assert.equal(typeof tag, 'string');
            assert.equal(typeof attributes, 'object');
        }
    }
    assert.ok(Object.isFrozen(CALL_TYPES));
});

test('each type has an icon of its own, since colour alone never tells two apart', () => {
    assert.equal(new Set(CALL_TYPES.map(type => JSON.stringify(type.shapes))).size, CALL_TYPES.length);
});

test('a data store call is a span of that type, and a span the trace no longer has is none', () => {
    assert.equal(isDataStoreCall({callType: 'DATA_STORE'}), true);
    assert.equal(isDataStoreCall({callType: 'SQL'}), false);
    assert.equal(isDataStoreCall({}), false);
    assert.equal(isDataStoreCall(undefined), false);
});

test('css classes are kebab case', () => {
    assert.equal(cssClass('INCOMING'), 'pk-gantt-type--incoming');
    assert.equal(cssClass('APP_CODE'), 'pk-gantt-type--app-code');
});
