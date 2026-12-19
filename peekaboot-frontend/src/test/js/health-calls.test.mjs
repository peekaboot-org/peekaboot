import assert from 'node:assert/strict';
import test from 'node:test';

import {callClass, keptBy, slowChecks} from '../../main/resources/META-INF/peekaboot/ui/dashboard/tabs/health-calls.js';

const THRESHOLD_MS = 1000;

function call(fields) {
    return {status: 'UP', timedOut: false, durationMs: 10, checks: [], ...fields};
}

function check(name, durationMs) {
    return {name, status: 'UP', durationMs, timedOut: false};
}

test('a timed-out call is timed out before it is a problem or slow', () => {
    assert.equal(callClass(call({status: 'DOWN', timedOut: true, durationMs: 2100}), THRESHOLD_MS), 'timed-out');
});

test('a call not UP is a problem before it is slow', () => {
    assert.equal(callClass(call({status: 'DOWN', durationMs: 3000}), THRESHOLD_MS), 'problem');
});

test('a call at the threshold is slow, one below it healthy', () => {
    assert.equal(callClass(call({durationMs: 1000}), THRESHOLD_MS), 'slow');
    assert.equal(callClass(call({durationMs: 999}), THRESHOLD_MS), 'healthy');
});

test('slow checks are the leaves at or over the threshold, slowest first', () => {
    const slow = slowChecks(call({
        checks: [check('ping', 2), check('db/dataSource', 1000), check('mail', 999), check('hung', 4000)]
    }), THRESHOLD_MS);

    assert.deepEqual(slow, [{name: 'hung', durationMs: 4000}, {name: 'db/dataSource', durationMs: 1000}]);
});

test('a check without a duration is never slow', () => {
    const slow = slowChecks(call({checks: [check('unmeasured', null), {name: 'missing', status: 'UP'}]}), THRESHOLD_MS);

    assert.deepEqual(slow, []);
});

test('problems keeps calls not UP or timed out; slow keeps calls at or over the threshold', () => {
    const healthy = call({id: 1, durationMs: 999});
    const down = call({id: 2, status: 'DOWN'});
    const timedOutUp = call({id: 3, timedOut: true, durationMs: 4000});
    const slow = call({id: 4, durationMs: 1000});
    const calls = [healthy, down, timedOutUp, slow];

    assert.deepEqual(calls.filter(keptBy('all', THRESHOLD_MS)), calls);
    assert.deepEqual(calls.filter(keptBy('problems', THRESHOLD_MS)), [down, timedOutUp]);
    assert.deepEqual(calls.filter(keptBy('slow', THRESHOLD_MS)), [timedOutUp, slow]);
});
