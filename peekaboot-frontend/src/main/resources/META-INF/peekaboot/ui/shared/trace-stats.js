/**
 * The stat line a trace shows wherever it is summarised - the Traces tab's list rows and
 * the dev toolbar's bar: span count, query count with the total query time, each other
 * data store's command count, log count, then the error and warning log-level badges - the overlay's own
 * Request/Spans/Queries/Logs tab order. One builder so the two surfaces cannot drift in wording, pluralisation, order
 * or the thresholds that colour the query time. Returns detached elements; each surface
 * decides how to separate them.
 */
import {el} from './dom.js';
import {badge} from './components.js';
import {formatCount, formatDurationMs} from './format.js';
import {durationSeverity, logLevelVariant, severityClass} from './severity.js';

const STORE_NAMES = {
    redis: 'Redis',
    memcached: 'Memcached',
    mongodb: 'MongoDB',
    cassandra: 'Cassandra',
    elasticsearch: 'Elasticsearch',
    couchbase: 'Couchbase',
    dynamodb: 'DynamoDB'
};

/** One text per store with commands, in the API's order: `1 Redis command`, `3 MongoDB commands`. An unknown system shows as the API names it. */
export function commandCountTexts(commandCounts, {locale} = {}) {
    return Object.entries(commandCounts || {})
        .filter(([, count]) => count > 0)
        .map(([system, count]) => formatCount(count, `${storeName(system)} command`, {locale}));
}

function storeName(system) {
    return Object.hasOwn(STORE_NAMES, system) ? STORE_NAMES[system] : system;
}

export function traceStatParts(summary, {features, locale} = {}) {
    const counts = summary.counts || {};
    const queries = counts.queries || {};
    const logs = counts.logs || {};
    const parts = [];
    if (counts.spans > 0) {
        parts.push(el('span', {className: 'pk-stat', text: formatCount(counts.spans, 'span', {locale})}));
    }
    if (queries.count > 0) {
        parts.push(durationStat(
                formatCount(queries.count, 'query', {plural: 'queries', locale}),
                queries.totalDurationMs,
                durationSeverity(queries.totalDurationMs, features),
                {locale}));
    }
    for (const text of commandCountTexts(queries.commandCounts, {locale})) {
        parts.push(el('span', {className: 'pk-stat', text}));
    }
    if (logs.count > 0) {
        parts.push(el('span', {className: 'pk-stat', text: formatCount(logs.count, 'log', {locale})}));
    }
    if (logs.errorCount > 0) {
        parts.push(badge(formatCount(logs.errorCount, 'error', {locale}), logLevelVariant('ERROR')));
    }
    if (logs.warnCount > 0) {
        parts.push(badge(formatCount(logs.warnCount, 'warning', {locale}), logLevelVariant('WARN')));
    }
    return parts;
}

/** The one wording for a trace that hit the max-spans-per-trace cap, wherever the trace is shown. */
export function truncatedBadge() {
    return badge('TRUNCATED', 'warn', {
        title: 'This trace hit the max-spans-per-trace cap - the oldest spans were dropped, so its span, query and log counts may be incomplete.'
    });
}

/** The one wording for a trace whose root span has not arrived, wherever the trace is shown. */
export function inProgressBadge() {
    return badge('IN PROGRESS', 'info', {
        title: 'The root span has not arrived, so this shows the spans that have. The request may still be running.'
    });
}

/** The one wording for a trace whose application stopped before its root span arrived, wherever the trace is shown. */
export function interruptedBadge() {
    return badge('INTERRUPTED', 'muted', {
        title: 'The application stopped before the root span arrived, so this trace will never complete. This shows the spans that did arrive.'
    });
}

/** Whether the trace's summary says it reached the slow-trace threshold, the rule the Slow bucket admits by. */
export function isSlowTrace(summary) {
    return (summary.reasons || []).some(reason => reason.kind === 'SLOW');
}

/** The one wording for a SLOW verdict: the backend's on a trace (the Traces tab, the overlay header) and the query threshold's on a query. */
export function slowBadge() {
    return badge('SLOW', 'warn');
}

/**
 * A `.pk-stat`: `lead` (a string or an element, the count or an icon) followed by the
 * duration in monospace, written in `locale` and coloured by `severity` (a severity.js
 * suffix, or '').
 */
export function durationStat(lead, ms, severity, {locale} = {}) {
    return el('span', {className: 'pk-stat'}, lead, ' ',
        el('span', {className: 'pk-stat__duration' + (severity ? ` ${severityClass(severity)}` : ''), text: formatDurationMs(ms, {locale})}));
}
