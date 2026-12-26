import assert from 'node:assert/strict';
import test from 'node:test';

import {commandCountTexts} from '../../main/resources/META-INF/peekaboot/ui/shared/trace-stats.js';

test('each store is named once, with its count pluralised', () => {
    assert.deepEqual(commandCountTexts({redis: 1, mongodb: 3}), ['1 Redis command', '3 MongoDB commands']);
});

test('the stores keep the order the API gave them', () => {
    assert.deepEqual(commandCountTexts({mongodb: 2, redis: 2}), ['2 MongoDB commands', '2 Redis commands']);
});

test('every known store has its display name', () => {
    const names = {
        redis: 'Redis', memcached: 'Memcached', mongodb: 'MongoDB', cassandra: 'Cassandra',
        elasticsearch: 'Elasticsearch', couchbase: 'Couchbase', dynamodb: 'DynamoDB'
    };
    for (const [system, name] of Object.entries(names)) {
        assert.deepEqual(commandCountTexts({[system]: 2}), [`2 ${name} commands`]);
    }
});

test('an unknown system shows as the API names it', () => {
    assert.deepEqual(commandCountTexts({neo4j: 5}), ['5 neo4j commands']);
    assert.deepEqual(commandCountTexts({toString: 1}), ['1 toString command']);
});

test('a store with no commands, no stores and no map show nothing', () => {
    assert.deepEqual(commandCountTexts({redis: 0, mongodb: 1}), ['1 MongoDB command']);
    assert.deepEqual(commandCountTexts({}), []);
    assert.deepEqual(commandCountTexts(undefined), []);
});
