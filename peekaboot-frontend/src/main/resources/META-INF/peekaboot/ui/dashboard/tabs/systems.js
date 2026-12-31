/**
 * The "Systems" tab: what the application talks to, as two tables (Incoming → this app, This
 * app → outgoing) from GET /api/systems. The server names every system and counts every
 * number; this tab formats them and links each to the Traces tab (systems-model.js).
 *
 * Fetched from its own endpoint, on the self-fetching-tab.js contract. While a caller's
 * names are still being looked up it asks again every two seconds, a few times, so the raw
 * addresses fill in without a reload. Nothing else refreshes on its own besides the
 * dashboard's 30 s update.
 */
import {callTypeIcon} from '../../shared/call-type-legend.js';
import {CALL_TYPES, cssClass} from '../../shared/call-types.js';
import {cardTable, cell, emptyState} from '../../shared/components.js';
import {el} from '../../shared/dom.js';
import {formatCount, formatDateTime} from '../../shared/format.js';
import {selfFetchingTab} from '../../shared/self-fetching-tab.js';
import {urlState} from '../../shared/url-filter.js';
import {
    DEFAULT_WINDOW,
    callerText,
    externalClientsText,
    incomingRows,
    moreCallersText,
    outgoingRow,
    refetchDelay,
    requestedRun,
    runChoices,
    runToKeep,
    stateFromUrl,
    tracesHash,
    trafficText,
    windowLabel
} from './systems-model.js';

export const id = 'systems';

const INCOMING_COLUMNS = ['Entry', 'Detail', 'Calls', 'Errors', 'p95', 'Stored traces'];
const OUTGOING_COLUMNS = ['System', 'Detail', 'Calls', 'Errors', 'p95', 'Stored traces'];
const NUMBER_CELLS = 4;

export function isAvailable(data, features) {
    return Boolean(features?.tracing);
}

export function create(container) {
    let selectedRun = null;      // null asks for the current run
    let selectedWindow = DEFAULT_WINDOW;
    let refetches = 0;           // names-pending refetches since the reader last asked for something
    let refetchTimer = null;
    let runningStart = null;     // the running app's start, as the last running answer gave it

    const runSelect = container.querySelector('#systems-run');
    const windowSelect = container.querySelector('#systems-window');

    const tab = selfFetchingTab({
        fetch: context => context.client.get('/api/systems', {params: requestParams()}),
        renderResult: (panel, result, context) => {
            unpinRunningApp(result, context);
            render(result, context);
            const delay = refetchDelay(result, refetches);
            if (delay !== null) {
                refetches += 1;
                refetchTimer = setTimeout(tab.refetch, delay);
            }
        },
        renderError: (panel, error) => {
            if (error.status === 404 && selectedRun !== null) {
                // a run the address names that is gone: show the running application, which the picker can then leave
                selectedRun = null;
                ask();
                return;
            }
            console.warn('Systems unavailable:', error);
            container.querySelector('#systems-ended-note').classList.add('hidden');
            container.querySelector('#systems-incoming').replaceChildren(emptyState('Systems are unavailable'));
            container.querySelector('#systems-outgoing').replaceChildren();
        }
    });

    const state = urlState({
        keys: ['run', 'window'],
        read: stateFromUrl,
        apply: ({run, window}) => {
            selectedRun = run;
            selectedWindow = window;
        },
        params: () => ({
            ...(selectedRun === null ? {} : {run: selectedRun}),
            ...(selectedWindow === DEFAULT_WINDOW ? {} : {window: selectedWindow})
        })
    });

    function requestParams() {
        return {...(selectedRun === null ? {} : {run: selectedRun}), window: selectedWindow};
    }

    // landing on an ended run leaves the running start unknown, so picking it asks for it by name
    function unpinRunningApp(response, context) {
        if (runToKeep(selectedRun, response) === selectedRun) return;
        selectedRun = null;
        state.save(context);
    }

    function reload() {
        clearTimeout(refetchTimer);
        refetches = 0;
        return tab.refetch();
    }

    function ask() {
        state.save(tab.context());
        return reload();
    }

    runSelect.addEventListener('change', () => {
        // the running application's run is asked for without a name: naming it would pin the view to it
        selectedRun = requestedRun(runSelect.value, runningStart);
        ask();
    });
    windowSelect.addEventListener('change', () => {
        selectedWindow = windowSelect.value;
        ask();
    });
    container.querySelector('#systems-refresh').addEventListener('click', reload);

    // the dashboard's 30 s update must not re-arm the capped refetches, or a lookup that never settles polls forever
    function update(data, context) {
        state.reconcile(context);
        clearTimeout(refetchTimer);
        return tab.load(container, context);
    }

    function show(data, context) {
        refetches = 0;
        return update(data, context);
    }

    function hide() {
        clearTimeout(refetchTimer);
        tab.stop();
    }

    function render(response, context) {
        const {locale, timeZone} = context;
        showControls(response, {locale, timeZone});
        container.querySelector('#systems-ended-note').classList.toggle('hidden', response.running);

        const revision = [locale, response.complete, response.run].join('|');
        const incoming = incomingRows(response.incoming);
        const incomingTarget = container.querySelector('#systems-incoming');
        if (incoming.length === 0) incomingTarget.replaceChildren(emptyState('No traced calls into the app'));
        else cardTable(incomingTarget, INCOMING_COLUMNS, incoming, {
            key: row => row.key,
            row: row => incomingRow(row, {locale, complete: response.complete}),
            revision
        });

        const outgoingTarget = container.querySelector('#systems-outgoing');
        if (response.outgoing.length === 0) outgoingTarget.replaceChildren(emptyState('No systems the app calls'));
        else cardTable(outgoingTarget, OUTGOING_COLUMNS, response.outgoing.map(outgoingRow), {
            key: row => row.key,
            row: row => outgoingTableRow(row, {locale, complete: response.complete}),
            revision
        });
    }

    function showControls(response, display) {
        if (response.running) runningStart = response.run;
        const choices = runChoices(response);
        runSelect.replaceChildren(...choices.map(choice => el('option', {
            text: choice.instant === null ? 'Running application' : formatDateTime(choice.instant, display),
            attrs: {value: choice.value}
        })));
        runSelect.value = response.run ?? '';
        runSelect.disabled = choices.length < 2;

        windowSelect.replaceChildren(...response.windows.map(window =>
            el('option', {text: windowLabel(window), attrs: {value: window}})));
        windowSelect.value = response.window ?? '';
        windowSelect.disabled = response.window === null;

        container.querySelector('#systems-summary').textContent = summary(response, display);
    }

    return {show, update, hide};
}

function summary(response, display) {
    if (!response.running) {
        const started = response.run ? ` that started ${formatDateTime(response.run, display)}` : '';
        return `What the app talked to in the run${started} · from stored traces`;
    }
    return `What the app talks to · ${windowLabel(response.window)} · from configuration and recorded traces`;
}

function incomingRow(row, {locale, complete}) {
    return el('tr', {},
        entryCell(row.kind, row.name),
        cell({}, ...incomingDetails(row, locale)),
        ...numberCells(row.traffic, {locale, complete}));
}

function incomingDetails(row, locale) {
    const details = [];
    if (row.callers) details.push(callersDetail(row.callers, locale));
    if (row.routes?.length > 0) {
        details.push(detail('routes', ...row.routes.flatMap((route, index) => [
            index > 0 ? ', ' : '',
            link(`${route.method} ${route.route}`, route.traffic.traces, formatCount(route.traffic.calls, 'call', {locale}))
        ])));
    }
    if (row.topics?.length > 0) details.push(detail('receives', row.topics.join(', ')));
    return details;
}

function callersDetail(callers, locale) {
    const lines = [
        ...callers.listed.map(callerText),
        externalClientsText(callers, {locale}),
        moreCallersText(callers, {locale})
    ].filter(Boolean);
    return detail('callers', el('span', {className: 'pk-systems__callers', text: lines.join(' · ')}));
}

function outgoingTableRow(row, {locale, complete}) {
    const idle = row.unused !== null;
    return el('tr', {className: idle ? 'pk-systems__row--unused' : undefined},
        entryCell(row.kind, row.name, `named from ${row.namedFrom}`),
        cell({},
            row.details.length > 0 ? detail(null, row.details.join(' · ')) : null,
            row.topics.length > 0 ? detail('sends', row.topics.join(', ')) : null),
        ...(idle
            ? [el('td', {className: 'pk-table__num', attrs: {colspan: NUMBER_CELLS}}, row.unused)]
            : numberCells(row.traffic, {locale, complete})));
}

/** The kind's chip and the entry's name, with the words naming where the name came from when there are any. */
function entryCell(kind, name, namedFrom) {
    const type = CALL_TYPES.find(candidate => candidate.id === kind.callType);
    return cell({},
        el('span', {className: `pk-systems__kind ${cssClass(type.id)}`}, callTypeIcon(type), kind.label),
        ' ',
        el('strong', {className: 'pk-systems__name', text: name}),
        namedFrom ? el('div', {className: 'pk-systems__named-from', text: namedFrom}) : null);
}

function detail(label, ...content) {
    return el('div', {className: 'pk-systems__detail'},
        label ? el('span', {className: 'pk-systems__label', text: `${label} `}) : null,
        ...content);
}

/** Calls, errors, p95 and stored traces as cells; each number links to the traces it counts. */
function numberCells(traffic, {locale, complete}) {
    const text = trafficText(traffic, {locale, complete});
    return [
        numberCell(text.calls, traffic.calls > 0, traffic.traces, text.countsNote),
        numberCell(text.errors, traffic.errors > 0, traffic.failedTraces, null, 'pk-systems__errors'),
        numberCell(text.p95, traffic.p95Ms != null, traffic.traces),
        numberCell(text.stored, traffic.storedTraces > 0, traffic.traces)
    ];
}

/** A number cell, a link where the number counts something: a link to nothing would open an empty list. */
function numberCell(text, counts, params, title, className) {
    return cell({className: 'pk-table__num', title: title ?? undefined},
        counts ? link(text, params, undefined, className) : text);
}

function link(text, params, title, className) {
    return el('a', {
        className: `pk-systems__link${className ? ` ${className}` : ''}`,
        text,
        title,
        attrs: {href: tracesHash(params)}
    });
}
