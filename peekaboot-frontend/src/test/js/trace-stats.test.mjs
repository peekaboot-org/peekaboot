import assert from 'node:assert/strict';
import test from 'node:test';

import {commandCountTexts} from '../../main/resources/META-INF/peekaboot/ui/shared/trace-stats.js';

test('each store is named once, with its count pluralised', () => {
    assert.deepEqual(commandCountTexts({Redis: 1, MongoDB: 3}), ['1 Redis command', '3 MongoDB commands']);
});

test('the stores keep the order the API gave them', () => {
    assert.deepEqual(commandCountTexts({MongoDB: 2, Redis: 2}), ['2 MongoDB commands', '2 Redis commands']);
});

test('a store shows under the name the API keys it by', () => {
    assert.deepEqual(commandCountTexts({riak: 5}), ['5 riak commands']);
    assert.deepEqual(commandCountTexts({toString: 1}), ['1 toString command']);
});

test('a store with no commands, no stores and no map show nothing', () => {
    assert.deepEqual(commandCountTexts({Redis: 0, MongoDB: 1}), ['1 MongoDB command']);
    assert.deepEqual(commandCountTexts({}), []);
    assert.deepEqual(commandCountTexts(undefined), []);
});
