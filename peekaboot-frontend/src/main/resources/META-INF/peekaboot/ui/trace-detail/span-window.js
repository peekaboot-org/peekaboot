/**
 * Time windows of spans, in epoch milliseconds, and the scale an async subtree is drawn on.
 */
import {instantMs} from '../shared/format.js';
import {spansOf} from '../shared/trace-spans.js';

const TRUNCATION_SLACK_MS = 1;

/** A span's start as epoch milliseconds, 0 for none: the falsy start the fallbacks in spans.js test for. */
export function startMs(span) {
    return instantMs(span.startTime) || 0;
}

/** A subtree's own wall-clock window: a child can outlive its parent, which is why this exists. */
export function subtreeWindowMs(span) {
    const end = Array.from(spansOf(span), member => startMs(member) + (member.durationMs || 0))
        .reduce((latest, memberEnd) => Math.max(latest, memberEnd));
    return Math.max(end - startMs(span), 0);
}

/**
 * The scale an async entry's descendants are drawn on. Its work is excluded from the trace's
 * duration, so most of it sits inside the window the chart already draws and shares that scale
 * with every other row. Only a subtree that runs past that window, or starts before it, gets a
 * window of its own, and its rows are then marked as scaled.
 */
export function asyncScale(entry, traceStart, traceDuration) {
    const start = startMs(entry);
    const window = subtreeWindowMs(entry);
    // the trace's duration and the entry's times are truncated apart, so they may disagree by 1ms
    const overflows = start + window > traceStart + traceDuration + TRUNCATION_SLACK_MS
        // a span with no start reads as 0, which would otherwise count as before the window
        || (start !== 0 && start < traceStart);
    return overflows
        ? {start, duration: window || 1, rescaled: true}
        : {start: traceStart, duration: traceDuration, rescaled: false};
}
