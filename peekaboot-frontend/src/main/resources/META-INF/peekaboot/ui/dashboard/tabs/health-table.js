/**
 * The Health tab's table of calls, newest first: one <tbody> per call, holding the call's row
 * and the detail row its toggle opens in place. A call's detail is fetched from
 * /api/health/history/{id} the first time the row opens.
 *
 * Rows update by key (see keyed.js), so a refresh leaves an open row open. The header is one more
 * keyed item, because keyedChildren removes every child of the table it did not build. A row's
 * signature carries the threshold, so a threshold change rebuilds the rows closed.
 */
import {badge, cell, disclosure, kvRow, loadingBlock} from '../../shared/components.js';
import {el, button} from '../../shared/dom.js';
import {keyedChildren} from '../../shared/keyed.js';
import {formatDateTimeWith, formatDurationMs, formatNumber, formatPlainValue} from '../../shared/format.js';
import {callClass, isSlow, keptBy, slowChecks} from './health-calls.js';

const PAGE_SIZE = 50;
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

    let calls = [];
    let kept = [];
    let shownBy = {thresholdMs: null, filter: null};
    // The rows shown: one page, and one more with every "Load more" until a threshold or filter change.
    let depth = PAGE_SIZE;

    loadMore.addEventListener('click', () => {
        depth += PAGE_SIZE;
        draw();
    });

    function render(nextCalls, {thresholdMs, filter}) {
        if (thresholdMs !== shownBy.thresholdMs || filter !== shownBy.filter) depth = PAGE_SIZE;
        calls = nextCalls;
        shownBy = {thresholdMs, filter};
        kept = calls.filter(keptBy(filter, thresholdMs));
        draw();
    }

    function draw() {
        const {thresholdMs, filter} = shownBy;
        const {locale, timeZone} = display();
        const shown = kept.slice(0, depth);
        const loadMoreHadFocus = document.activeElement === loadMore;

        table.hidden = shown.length === 0;
        noCalls.hidden = shown.length > 0;
        noCalls.textContent = filter === 'all' || calls.length === 0 ? NO_CALLS : NO_CALLS_KEPT;
        keyedChildren(table, [HEADER, ...shown], {
            key: item => (item === HEADER ? 'header' : String(item.id)),
            signature: item => (item === HEADER ? '' : JSON.stringify([item, thresholdMs, locale, timeZone])),
            build: item => (item === HEADER ? header() : callBody(item))
        });

        const olderCallsExist = kept.length > shown.length;
        more.classList.toggle('hidden', !olderCallsExist);
        if (olderCallsExist) {
            container.querySelector('#health-shown').textContent = `Showing the ${formatNumber(shown.length, {locale})} newest calls`;
        }
        // A button that hides drops focus to the top of the page. The reader was at the end of the table.
        if (loadMoreHadFocus && !olderCallsExist) table.querySelector('tbody:last-child .pk-health-toggle')?.focus();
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
            loading ??= showCallDetail(detail, client, call.id, {thresholdMs, locale: dateOptions.locale});
        };
        toggle.addEventListener('click', () => {
            if (region.isExpanded()) loadDetail();
        });

        const body = el('tbody', {attrs: {'data-call-id': String(call.id)}},
            el('tr', {className: `pk-health-call pk-health-call--${callClass(call, thresholdMs)}`},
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

    /** Lists as many pages as it takes to show the call, opens its row and scrolls it into view. */
    function reveal(id) {
        const index = kept.findIndex(call => call.id === id);
        if (index < 0) return;
        if (index >= depth) {
            depth = Math.ceil((index + 1) / PAGE_SIZE) * PAGE_SIZE;
            draw();
        }
        const body = table.querySelector(`tbody[data-call-id="${id}"]`);
        expanders.get(body)();
        body.scrollIntoView({block: 'nearest'});
    }

    return {render, reveal};
}

function header() {
    return el('thead', {}, el('tr', {},
        ...COLUMNS.map(label => el('th', {className: 'pk-label', text: label, attrs: {scope: 'col'}}))));
}

function statusCell(call) {
    return cell({className: 'pk-table__shrink'},
        statusBadge(call.status),
        call.timedOut ? timedOutBadge() : null);
}

function statusBadge(status) {
    return badge(status, status === 'UP' ? 'ok' : 'error');
}

function timedOutBadge() {
    return badge('timed out', 'warn');
}

async function showCallDetail(target, client, id, options) {
    target.replaceChildren(loadingBlock('Loading the call...'));
    try {
        renderCallDetail(target, await loadCallDetail(client, id), options);
    } catch (error) {
        target.replaceChildren(el('p', {className: 'pk-note', text: `Failed to load the call: ${error.message}`}));
    }
}

/** The call with every component, or `{gone: true}` once the history no longer holds it. */
export async function loadCallDetail(client, id) {
    try {
        return {call: await client.get(`/api/health/history/${id}`)};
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
