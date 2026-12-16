import assert from 'node:assert/strict';
import test from 'node:test';

import {isRouteId} from '../../main/resources/META-INF/peekaboot/ui/shared/url-state.js';

test('isRouteId accepts the characters a trace or span id is made of', () => {
    assert.equal(isRouteId('a1B_-'), true);
    assert.equal(isRouteId('0af3c2d1e4b5a697'), true);
});

test('isRouteId rejects anything that could break out of a selector or an API path', () => {
    for (const value of ['a"],*', 'a b', '', undefined, 42]) {
        assert.equal(isRouteId(value), false, `${typeof value} ${JSON.stringify(value)}`);
    }
});
