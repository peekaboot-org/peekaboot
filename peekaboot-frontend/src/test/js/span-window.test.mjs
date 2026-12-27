import assert from 'node:assert/strict';
import test from 'node:test';

import {asyncScale, startMs} from '../../main/resources/META-INF/peekaboot/ui/trace-detail/span-window.js';

const at = ms => new Date(1_000_000 + ms).toISOString();
const span = (startOffsetMs, durationMs, ...children) =>
    ({startTime: at(startOffsetMs), durationMs, children});

// the trace's window runs from offset 0 for 1000ms
const TRACE_START = Date.parse(at(0));
const TRACE_DURATION = 1000;

test('an async subtree that ends inside the trace window keeps the trace scale', () => {
    const entry = span(100, 50, span(120, 200));

    assert.deepEqual(asyncScale(entry, TRACE_START, TRACE_DURATION),
        {start: TRACE_START, duration: TRACE_DURATION, rescaled: false});
});

test('an async subtree ending exactly at the window end still fits', () => {
    const entry = span(900, 50, span(900, 100));

    assert.equal(asyncScale(entry, TRACE_START, TRACE_DURATION).rescaled, false);
});

test('a child that outlives the entry past the window end rescales to the subtree', () => {
    const entry = span(900, 50, span(920, 300));

    assert.deepEqual(asyncScale(entry, TRACE_START, TRACE_DURATION),
        {start: TRACE_START + 900, duration: 320, rescaled: true});
});

test('a subtree that starts before the window start rescales', () => {
    const entry = span(-50, 20);

    assert.deepEqual(asyncScale(entry, TRACE_START, TRACE_DURATION),
        {start: TRACE_START - 50, duration: 20, rescaled: true});
});

test('a subtree with no start time is not taken for one that starts before the window', () => {
    const entry = {durationMs: 20, children: []};

    assert.equal(asyncScale(entry, TRACE_START, TRACE_DURATION).rescaled, false);
});

test('a zero-length overflowing subtree keeps a non-zero scale', () => {
    const entry = span(1500, 0);

    assert.equal(asyncScale(entry, TRACE_START, TRACE_DURATION).duration, 1);
});

// the trace's duration and the entry's times are truncated to the millisecond apart
test('an async subtree ending one millisecond past the window, as truncation can make it, still fits', () => {
    const entry = span(900, 101);

    assert.equal(asyncScale(entry, TRACE_START, TRACE_DURATION).rescaled, false);
});

test('an async subtree ending two milliseconds past the window rescales', () => {
    const entry = span(900, 102);

    assert.equal(asyncScale(entry, TRACE_START, TRACE_DURATION).rescaled, true);
});

test('a task ending 0.8ms inside a request whose window truncation shortened keeps the trace scale', () => {
    const request = {startTime: '2026-12-27T12:00:00.000900Z'};
    const task = {startTime: '2026-12-27T12:00:00.001000Z', durationMs: 9, children: []};

    // the request ends at .010800, served as a 9ms duration
    assert.equal(asyncScale(task, startMs(request), 9).rescaled, false);
});
