/**
 * What the Systems tab says, as plain data: the link each number carries, the words of a
 * traffic cell and of a caller, and the table rows. Dependency-free of the DOM so node tests
 * cover it. Nothing is computed here: every number, name and link map comes from
 * /api/systems.
 */
import {formatCount, formatDurationMs, formatNumber, instantMs} from '../../shared/format.js';
import {buildAppHash} from '../../shared/url-state.js';

/** The backend's SystemKind, each with its label and the call type whose icon and colour it borrows. */
export const SYSTEM_KINDS = Object.freeze([
    {id: 'SQL', label: 'SQL', callType: 'SQL'},
    {id: 'DATA_STORE', label: 'Data store', callType: 'DATA_STORE'},
    {id: 'MESSAGING', label: 'Messaging', callType: 'MESSAGING'},
    {id: 'HTTP', label: 'HTTP', callType: 'OUTGOING'},
    {id: 'MAIL', label: 'Mail', callType: 'MESSAGING'}
].map(Object.freeze));

/** The backend's NamedFrom, as the muted words beside a system's name. */
const NAMED_FROM = Object.freeze({
    POOL: 'pool',
    BEAN: 'bean',
    DATABASE: 'database',
    PRODUCT: 'product',
    CONFIG_KEY: 'config key',
    HOST: 'host',
    CLUSTER: 'cluster',
    BOOTSTRAP_SERVER: 'bootstrap server'
});

const INCOMING_KINDS = Object.freeze({
    HTTP: {label: 'HTTP API', callType: 'INCOMING'},
    MESSAGING: {label: 'Messaging', callType: 'MESSAGING'},
    SCHEDULED: {label: 'Scheduled', callType: 'BACKGROUND'}
});

const WINDOW_LABELS = Object.freeze({'15m': 'last 15 min', '24h': 'last 24 hours', run: 'this run'});

/** The backend's TrafficWindow, by wire name. */
export const WINDOWS = Object.freeze(Object.keys(WINDOW_LABELS));

export const DEFAULT_WINDOW = '15m';

/** The URL's `run` and `window` as this tab's state; a value the API would refuse falls back to the default. */
export function stateFromUrl(params) {
    const run = Number.isNaN(instantMs(params?.run)) ? null : params.run;
    const window = WINDOWS.includes(params?.window) ? params.window : DEFAULT_WINDOW;
    return {run, window};
}

/**
 * The run picker's choices: each ended run, and the running app's start where known. Without a start the running
 * app has no entry in `runs`, so it gets one of its own, with a null instant and an empty value.
 */
export function runChoices(response) {
    const choices = response.runs.map(run => ({value: run, instant: run}));
    return response.running && response.run === null ? [{value: '', instant: null}, ...choices] : choices;
}

/** The `run` to ask for when the picker lands on `value`: null for the running app, whose run is never named. */
export function requestedRun(value, runningStart) {
    return value === '' || value === runningStart ? null : value;
}

/** The run to keep asking for once `response` is in: a running answer needs no name, which would pin the view to it. */
export function runToKeep(selectedRun, response) {
    return response.running ? null : selectedRun;
}

const REFETCH_DELAY_MS = 2000;
const MAX_REFETCHES = 10;

// The API names these parameters after /api/traces; the Traces tab's hash names them shorter.
const HASH_KEY = Object.freeze({rootActionType: 'type', callType: 'calls', rootOperation: 'op'});

/** The Traces-tab hash that lists what `apiParams` (an /api/traces query) lists. */
export function tracesHash(apiParams) {
    const params = {};
    for (const [key, value] of Object.entries(apiParams ?? {})) params[HASH_KEY[key] ?? key] = value;
    return buildAppHash({tab: 'traces', params});
}

/** How long to wait before asking again while names are pending, null when to stop; `attempt` counts the refetches so far. */
export function refetchDelay(response, attempt) {
    return response?.namesPending && attempt < MAX_REFETCHES ? REFETCH_DELAY_MS : null;
}

/** The window picker's wording for a window the API names. */
export function windowLabel(window) {
    return WINDOW_LABELS[window] ?? window;
}

/**
 * The words of one traffic block. `complete` false means the counters were not kept, so calls,
 * errors and p95 are those of the stored traces and `countsNote` says so.
 */
export function trafficText(traffic, {locale, complete = true} = {}) {
    return {
        calls: formatNumber(traffic.calls, {locale}),
        errors: formatNumber(traffic.errors, {locale}),
        p95: traffic.p95Ms == null ? '–' : formatDurationMs(traffic.p95Ms, {locale}),
        stored: `in ${formatCount(traffic.storedTraces, 'stored trace', {locale})}`,
        countsNote: complete ? null : 'Counted from the stored traces of this run'
    };
}

/** One listed caller as a line: its names, or the raw address where it is shared or has none yet. */
export function callerText(row) {
    if (row.shared) return `${row.address} (shared address)`;
    const [first, ...others] = row.names;
    let text = row.address;
    if (first) text += ` → ${first}${others.length > 0 ? ` (+${others.length})` : ''}`;
    else if (row.namesPending) text += ' …';
    if (row.via) text += ` via ${row.via}`;
    return text;
}

/** The line for the callers whose address is not recorded, or null when there are none. */
export function externalClientsText(callers, {locale} = {}) {
    return callers.externalCalls > 0
        ? `External clients · ${formatCount(callers.externalCalls, 'call', {locale})}`
        : null;
}

/** The line for the callers past the listed ones, or null when none are left out. */
export function moreCallersText(callers, {locale} = {}) {
    return callers.more > 0
        ? `${formatNumber(callers.more, {locale})} more · ${formatCount(callers.moreCalls, 'call', {locale})}`
        : null;
}

/** The incoming table's rows, one per entry point that has one, in the order the tab shows them. */
export function incomingRows(incoming) {
    const rows = [];
    if (incoming.http) {
        const {http} = incoming;
        rows.push({
            key: 'http',
            kind: INCOMING_KINDS.HTTP,
            name: formatCount(http.routeCount, 'route'),
            routes: http.topRoutes,
            callers: http.callers,
            traffic: http.traffic
        });
    }
    for (const broker of incoming.brokers) {
        rows.push({
            key: `broker:${broker.system}`,
            kind: INCOMING_KINDS.MESSAGING,
            name: broker.system,
            topics: broker.topics,
            traffic: broker.traffic
        });
    }
    if (incoming.scheduled) {
        rows.push({key: 'scheduled', kind: INCOMING_KINDS.SCHEDULED, name: 'Scheduled tasks', traffic: incoming.scheduled.traffic});
    }
    return rows;
}

/** The outgoing table's row for one system: its kind, the words beside its name and its detail parts. */
export function outgoingRow(system) {
    const kind = SYSTEM_KINDS.find(candidate => candidate.id === system.kind);
    const {details} = system;
    return {
        key: `${system.kind}:${system.name}`,
        kind,
        name: system.name,
        namedFrom: NAMED_FROM[system.namedFrom] ?? system.namedFrom,
        details: [
            details.product,
            details.database,
            details.schema,
            ...details.hosts,
            ...details.bootstrapServers,
            details.clusterId && `cluster ${details.clusterId}`,
            details.baseUrl,
            details.configKey
        ].filter(Boolean),
        topics: system.topics,
        unused: unusedWord(system),
        traffic: system.traffic
    };
}

/** What an unused row says in place of its numbers: "idle", or "no traced calls" for a kind that is never traced. */
function unusedWord(system) {
    if (!system.callsTraced && system.traffic.calls === 0) return 'no traced calls';
    return system.idle ? 'idle' : null;
}
