/**
 * A span's call target as the details panel lists it, apart from the DOM: one row per fact the
 * server derived, each part carrying the origin the server gave it, so the panel can mark what came
 * from the application's configuration instead of from the span.
 */

import {systemName} from '../shared/system-names.js';

const SENDS_OR_RECEIVES = {SEND: 'Sends', RECEIVE: 'Receives'};

const NOTES = {
    DATA_STORE: "Not recorded on the span; Peekaboot read it from the application's Redis configuration.",
    SQL: 'Not recorded on the span; Peekaboot matched it to the configured data source.'
};

// Each call type's rows in display order: the call's key, the row's label and how its value reads.
const ROW_SHAPES = {
    OUTGOING: [
        ['baseUrl', 'Base URL', String],
        ['path', 'Path', String],
        ['query', 'Query', parameters => parameters.map(({name, value}) => `${name} = ${value}`)]
    ],
    SQL: [
        ['system', 'System', systemName],
        ['hosts', 'Host', hosts => hosts.join(', ')],
        ['database', 'Database', String],
        ['dataSource', 'Data source', String]
    ],
    DATA_STORE: [
        ['system', 'System', systemName],
        ['hosts', 'Host', hosts => hosts.join(', ')],
        ['database', 'Database index', String]
    ],
    MESSAGING: [
        ['destination', 'Destination', String],
        ['direction', 'Direction', direction => SENDS_OR_RECEIVES[direction] || direction]
    ]
};

/**
 * The rows of `call` for `callType`: `[{label, parts: [{text, origin}]}]`. A fact the server left
 * null gives no row, and a call type without a target shape gives none.
 */
export function targetRows(callType, call) {
    if (!call) return [];
    return (ROW_SHAPES[callType] || []).flatMap(([key, label, read]) => {
        const attributed = call[key];
        if (attributed?.value == null) return [];
        const texts = [read(attributed.value)].flat();
        if (texts.length === 0) return [];
        return [{label, parts: texts.map(text => ({text, origin: attributed.origin}))}];
    });
}

/** What a "from configuration" marker explains for a span of `callType`. */
export function configurationNote(callType) {
    return NOTES[callType] || NOTES.SQL;
}
