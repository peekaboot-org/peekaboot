/**
 * Trace-detail overlay - Logs tab: the filterable log list. Every row names its span
 * (a click filters to it) and carries that span's full id as a copyable control - the
 * one place a span's id lives, since the Spans tab tree shows none (too crowded with a
 * full id on every row); a span's own logs are listed in place there instead, in its
 * logs panel (spans.js).
 */
import {el, button} from '../../shared/dom.js';
import {LOG_LEVELS} from '../../shared/severity.js';
import {copyableId} from '../../shared/copyable.js';
import {emptyState} from '../../shared/components.js';
import {logEntry} from '../../shared/log-entry.js';
import {spanTreeLink} from '../span-tree-link.js';
import {traceSpans} from '../../shared/trace-spans.js';

/** A spanId -> label lookup over every span of the trace, to name the span each log row belongs to. */
function buildSpanNames(trace) {
    return new Map(Array.from(traceSpans(trace), span => [span.spanId, span.label]));
}

function logRow(log, spanNames, dateOptions, view, onFilterToSpan) {
    const spanId = log.spanId || '';

    const spanName = spanNames.get(spanId) || spanId;
    const nameButton = button({
        className: 'pk-unbutton pk-log__span',
        text: spanName,
        title: spanId,
        attrs: {'data-span-id': spanId, 'aria-label': `Filter logs to span ${spanName}`}
    });
    nameButton.addEventListener('click', () => {
        if (spanId) onFilterToSpan(spanId);
    });

    const spanRow = el('span', {className: 'pk-log__span-row'}, nameButton);
    // Cross-link to the span's row in the Spans tab tree - distinct from the name
    // button beside it, which filters this list (see trace-detail.js's goToSpan).
    if (view.goToSpan && spanId) {
        spanRow.append(spanTreeLink(spanId, view.goToSpan, `Show span ${spanId} in the span tree`));
    }

    return logEntry(log, dateOptions,
        el('span', {className: 'pk-log__span-cell'}, spanRow, copyableId(spanId, {label: 'spanId', truncate: true})));
}

/**
 * `view.filters` (`{q, level, span}`, see url-state.js) seeds this tab's state from the URL
 * when this is the tab restored at overlay-open time - a "?span=..." deep link, or one this
 * tab's own filter-to-span click just wrote.
 * `view.setFilters(next)` reports every change back so it round-trips into the hash. Both
 * are optional - the dev toolbar's open path (no urlState at all) leaves filtering purely
 * local. `view.locale`/`view.timeZone` are the display settings for the timestamps;
 * `view.locale` is the reader's shared locale on the toolbar's path too (its own
 * readLocaleSetting() read), but `view.timeZone` stays dashboard-only, and the browser's
 * own applies where it is absent.
 */
export function render(container, trace, view = {}) {
    const spanNames = buildSpanNames(trace);
    const logs = trace.data.logs || [];

    if (logs.length === 0) {
        container.replaceChildren(emptyState('No logs recorded for this trace'));
        return;
    }

    // Single source of truth for the three filters - renderView() below renders the
    // controls FROM this, instead of the controls' own DOM values, so a re-render (the
    // span filter changing) cannot wipe out the text/level filters.
    //
    // state.level is validated against LOG_LEVELS (as trace-detail.js validates the
    // subview): an unrecognized value from the URL matches none of the <option>s, so the
    // <select> would show "All Levels" while applyFilters() kept filtering by the bogus
    // value underneath - a dropdown claiming no filter while silently hiding every row.
    const state = {
        q: view.filters?.q || '',
        level: LOG_LEVELS.includes(view.filters?.level) ? view.filters.level : '',
        span: view.filters?.span || null
    };

    function publishFilters() {
        const next = {};
        if (state.q) next.q = state.q;
        if (state.level) next.level = state.level;
        if (state.span) next.span = state.span;
        view.setFilters?.(next);
    }

    function filterToSpan(spanId) {
        state.span = spanId;
        publishFilters();
        renderView();
    }

    function renderView() {
        const dateOptions = {locale: view.locale, timeZone: view.timeZone};
        const list = el('div', {attrs: {id: 'pk-logs-list'}},
            ...logs.map(log => logRow(log, spanNames, dateOptions, view, filterToSpan)));
        const noMatch = emptyState('No logs match the filters');
        noMatch.id = 'pk-logs-empty';
        container.replaceChildren(filterBar(state, spanNames), list, noMatch);

        // Establishes the initial visibility (filters restored from the URL, or a span
        // filter set before this render) before any control has fired an event.
        applyFilters(container, state);

        container.querySelector('#pk-log-filter').addEventListener('input', event => {
            state.q = event.target.value;
            applyFilters(container, state);
            publishFilters();
        });
        container.querySelector('#pk-log-level').addEventListener('change', event => {
            state.level = event.target.value;
            applyFilters(container, state);
            publishFilters();
        });
        container.querySelector('#pk-clear-span-filter')?.addEventListener('click', () => {
            state.span = null;
            publishFilters();
            renderView();
        });
    }

    renderView();
}

function filterBar(state, spanNames) {
    const input = el('input', {attrs: {type: 'text', placeholder: 'Filter logs...', 'aria-label': 'Filter logs', id: 'pk-log-filter'}});
    input.value = state.q;

    const select = el('select', {attrs: {id: 'pk-log-level', 'aria-label': 'Log level'}},
        el('option', {text: 'All Levels', attrs: {value: ''}}),
        ...LOG_LEVELS.map(level => el('option', {text: level})));
    select.value = state.level;

    const bar = el('div', {className: 'pk-logs-filter'}, input, select);
    if (state.span) bar.append(spanFilterChip(state.span, spanNames));
    return bar;
}

/** The active span filter as a chip: "name (shortId)", or the short id alone with the full id as its title. */
function spanFilterChip(spanId, spanNames) {
    const shortId = spanId.slice(0, 8);
    const spanName = spanNames.get(spanId);
    let label;
    let title;
    if (spanName) {
        const shortName = spanName.length > 20 ? spanName.substring(0, 20) + '...' : spanName;
        label = `${shortName} (${shortId})`;
    } else {
        label = shortId;
        title = spanId;
    }
    return el('span', {className: 'pk-logs-filter-span', title},
        `Span: ${label} `,
        button({
            className: 'pk-unbutton pk-logs-filter-span-clear',
            text: '×',
            attrs: {id: 'pk-clear-span-filter', 'aria-label': 'Clear span filter'}
        }));
}

function applyFilters(container, state) {
    const text = state.q.toLowerCase();
    container.querySelectorAll('.pk-log').forEach(item => {
        const message = item.querySelector('.pk-log__message').textContent.toLowerCase();
        const matchText = !text || message.includes(text);
        const matchLevel = !state.level || item.dataset.level === state.level;
        const matchSpan = !state.span || item.dataset.spanId === state.span;
        item.classList.toggle('pk-log--hidden', !(matchText && matchLevel && matchSpan));
    });
    container.querySelector('#pk-logs-empty').hidden = Boolean(container.querySelector('.pk-log:not(.pk-log--hidden)'));
}
