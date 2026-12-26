/** The Spans tab's call-type filter, apart from the DOM: what each span's row shows for a selection. */
import {callTypeOf} from '../shared/call-types.js';

/**
 * Each span's row state under `selected`, over the trees `tops`: 'match' for a span of a selected
 * type, 'context' for one that is not but has a match below it (it stays, dimmed, as the way
 * there), 'hidden' for the rest. Without a selection every span matches.
 */
export function rowStates(tops, selected) {
    const states = new Map();
    const settle = span => {
        let matchBelow = false;
        for (const child of span.children || []) matchBelow = settle(child) || matchBelow;
        const matches = selected.size === 0 || selected.has(callTypeOf(span));
        states.set(span.spanId, matches ? 'match' : (matchBelow ? 'context' : 'hidden'));
        return matches || matchBelow;
    };
    tops.forEach(settle);
    return states;
}
