/**
 * The Health tab's table of calls, newest first: one <tbody> per call, holding the call's row
 * and the detail row its toggle opens in place. A call's detail is fetched from
 * /api/health/history/{id} the first time the row opens.
 *
 * Rows update by key (see keyed.js), so a refresh leaves an open row open. The header is one more
 * keyed item, because keyedChildren removes every child of the table it did not build. A row's
 * signature carries the threshold, so a threshold change rebuilds the rows closed.
 */
import {badge, cell, disclosure, kvRow, loadMoreFooter, loadingBlock, tableHead} from '../../shared/components.js';
import {el, button} from '../../shared/dom.js';
import {keyedChildren} from '../../shared/keyed.js';
import {formatDateTimeWith, formatDurationMs, formatNumber, formatPlainValue} from '../../shared/format.js';
import {healthSeverity} from '../../shared/severity.js';
import {isSlow, keptBy, slowChecks} from './health-calls.js';

const PAGE_SIZE = 50;
const REVEAL_CHUNK = 250;
const COLUMNS = ['Time', 'Duration', 'Status', 'HTTP', 'Slow checks'];
const HEADER = {};
const TIME_OPTIONS = {month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit'};
const NO_CALLS = 'No calls to /peekaboot/api/health in the last 24 hours.';
const NO_CALLS_KEPT = 'No calls in the last 24 hours match this filter.';
const GONE = 'This call is no longer in the history.';

/**
 * Binds the table to the panel's `#health-calls`, `#no-health-calls` and `#health-more` parts.
 * `display()` answers the reader's current {locale, timeZone}.
 */
export function createHealthTable(container, {client, display}) {
    const table = container.querySelector('#health-calls');
    const noCalls = container.querySelector('#no-health-calls');
    const more = container.querySelector('#health-more');
    const loadMore = container.querySelector('#health-load-more');
    // <tbody> -> opens its row and loads the detail, for reveal()
    const expanders = new WeakMap();
    // call -> its JSON, which every draw would otherwise serialise again for each row built so far
    const callJson = new WeakMap();

    let calls = [];
    let kept = [];
    // the failure text while the last load failed, which a filter or threshold change must not replace with "no calls"
    let failure = null;
    let shownBy = {thresholdMs: null, filter: null};
    // The rows shown: one page, and one more with every "Load more" until a threshold or filter change.
    let depth = PAGE_SIZE;
    // counts the render, failure and reveal calls, so a reveal that a newer one overtook stops growing the rows
    let generation = 0;
    // the call a reveal is still growing the rows towards, which a refresh with the same settings picks up again
    let revealing = null;

    loadMore.addEventListener('click', () => {
        depth += PAGE_SIZE;
        draw();
    });

    /** A successful load: the calls it brought take the failure's place. */
    function clearFailure() {
        failure = null;
    }

    function render(nextCalls, {thresholdMs, filter}) {
        generation++;
        if (thresholdMs !== shownBy.thresholdMs || filter !== shownBy.filter) {
            depth = PAGE_SIZE;
            revealing = null;
        }
        calls = nextCalls;
        shownBy = {thresholdMs, filter};
        kept = calls.filter(keptBy(filter, thresholdMs));
        draw();
        if (revealing !== null) reveal(revealing);
    }

    function draw() {
        const {thresholdMs, filter} = shownBy;
        const {locale, timeZone} = display();
        const shown = kept.slice(0, depth);

        if (failure !== null) {
            table.hidden = true;
            more.classList.add('hidden');
            noCalls.textContent = failure;
            noCalls.hidden = false;
            return;
        }
        table.hidden = shown.length === 0;
        noCalls.hidden = shown.length > 0;
        noCalls.textContent = filter === 'all' || calls.length === 0 ? NO_CALLS : NO_CALLS_KEPT;
        keyedChildren(table, [HEADER, ...shown], {
            key: item => (item === HEADER ? 'header' : String(item.id)),
            signature: item => (item === HEADER ? '' : `${serialised(item)}|${thresholdMs}|${locale}|${timeZone}`),
            build: item => (item === HEADER ? tableHead(COLUMNS) : callBody(item))
        });

        loadMoreFooter({more, shown: container.querySelector('#health-shown'), button: loadMore}, {
            olderExist: kept.length > shown.length,
            text: `Showing the ${formatNumber(shown.length, {locale})} newest calls`,
            lastItemToFocus: () => table.querySelector('tbody:last-child .pk-health-toggle')
        });
    }

    function serialised(call) {
        if (!callJson.has(call)) callJson.set(call, JSON.stringify(call));
        return callJson.get(call);
    }

    function callBody(call) {
        const {thresholdMs} = shownBy;
        const dateOptions = display();
        const toggle = button({className: 'pk-unbutton pk-health-toggle', text: formatDateTimeWith(call.start, TIME_OPTIONS, dateOptions)});
        const detail = el('td', {attrs: {colspan: String(COLUMNS.length)}});
        const detailRow = el('tr', {className: 'pk-health-detail'}, detail);
        const region = disclosure(toggle, detailRow);

        let loading = null;
        const loadDetail = () => {
            loading ??= showCallDetail(detail, client, call.id, {thresholdMs, locale: dateOptions.locale}).then(shown => {
                if (!shown) loading = null;
            });
        };
        toggle.addEventListener('click', () => {
            if (region.isExpanded()) loadDetail();
        });

        const body = el('tbody', {attrs: {'data-call-id': String(call.id)}},
            el('tr', {className: 'pk-health-call'},
                cell({className: 'pk-table__shrink'}, toggle),
                cell({className: 'pk-table__num pk-table__shrink'}, formatDurationMs(call.durationMs, dateOptions)),
                statusCell(call),
                cell({className: 'pk-table__num pk-table__shrink'}, String(call.httpStatus)),
                cell({}, slowChecks(call, thresholdMs)
                    .map(check => `${check.name} ${formatDurationMs(check.durationMs, dateOptions)}`)
                    .join(', '))),
            detailRow);
        expanders.set(body, () => {
            region.setExpanded(true);
            loadDetail();
        });
        return body;
    }

    /**
     * Opens the call's row and scrolls it into view. A call below the rows built is reached by
     * growing them a chunk per frame, so a far call does not block the page; anything newer stops that.
     */
    function reveal(id) {
        const mine = ++generation;
        revealing = null;
        // the rows are not drawn while the failure is shown, so there is nothing to open
        if (failure !== null) return;
        const index = kept.findIndex(call => call.id === id);
        if (index < 0) return;
        const wanted = Math.ceil((index + 1) / PAGE_SIZE) * PAGE_SIZE;
        const growTowardsCall = () => {
            if (mine !== generation) return;
            depth = Math.min(wanted, depth + REVEAL_CHUNK);
            draw();
            if (depth < wanted) {
                revealing = id;
                requestAnimationFrame(growTowardsCall);
            } else {
                revealing = null;
                openRow(id);
            }
        };
        if (index < depth) openRow(id);
        else growTowardsCall();
    }

    function openRow(id) {
        const body = table.querySelector(`tbody[data-call-id="${id}"]`);
        expanders.get(body)();
        body.scrollIntoView({block: 'nearest'});
    }

    /** Says why the history is missing, in place of the table. */
    function showFailure(error) {
        console.warn('Health history unavailable:', error);
        generation++;
        revealing = null;
        failure = `Failed to load the health history: ${error.message}`;
        draw();
    }

    return {render, reveal, showFailure, clearFailure};
}

function statusCell(call) {
    return cell({className: 'pk-table__shrink'},
        statusBadge(call.status),
        call.timedOut ? timedOutBadge() : null);
}

function statusBadge(status) {
    return badge(status, healthSeverity(status));
}

function timedOutBadge() {
    return badge('timed out', 'warn');
}

/** False where the load failed, so the row's next opening tries again. */
async function showCallDetail(target, client, id, options) {
    target.replaceChildren(loadingBlock('Loading the call...'));
    try {
        const detail = await loadCallDetail(client, id);
        if (detail !== null) renderCallDetail(target, detail, options);
        return true;
    } catch (error) {
        console.warn('Health call unavailable:', error);
        target.replaceChildren(el('p', {className: 'pk-note', text: `Failed to load the call: ${error.message}`}));
        return false;
    }
}

/**
 * The call with every component, `{gone: true}` once the history no longer holds it, or null
 * once a newer request for the same call overtook this one.
 */
export async function loadCallDetail(client, id) {
    try {
        const call = await client.get(`/api/health/history/${id}`);
        return call === null ? null : {call};
    } catch (error) {
        if (error.status === 404) return {gone: true};
        throw error;
    }
}

/** Every component of the call with its status, duration and details, leaves at or over `thresholdMs` marked slow. */
export function renderCallDetail(target, detail, {thresholdMs, locale} = {}) {
    if (detail.gone) {
        target.replaceChildren(el('p', {className: 'pk-note', text: GONE}));
        return;
    }
    target.replaceChildren(componentList(detail.call.components, {thresholdMs, locale}));
}

function componentList(components, options) {
    return el('ul', {className: 'pk-health-components'},
        ...Object.entries(components ?? {}).map(([name, component]) => componentItem(name, component, options)));
}

function componentItem(name, component, options) {
    const nested = Object.keys(component.components ?? {}).length > 0;
    const slow = !nested && isSlow(component.durationMs, options.thresholdMs);
    const details = Object.entries(component.details ?? {});
    return el('li', {className: 'pk-health-component' + (slow ? ' pk-health-component--slow' : ''), attrs: {'data-component': name}},
        el('div', {className: 'pk-health-component__head'},
            el('span', {className: 'pk-health-component__name', text: name}),
            statusBadge(component.status),
            el('span', {className: 'pk-health-component__duration', text: formatDurationMs(component.durationMs, options)}),
            component.timedOut ? timedOutBadge() : null,
            slow ? badge('slow', 'warn') : null),
        details.length > 0
            ? el('div', {className: 'pk-health-component__details'},
                ...details.map(([key, value]) => kvRow(key, formatPlainValue(value), {tight: true, mono: true})))
            : null,
        nested ? componentList(component.components, options) : null);
}
