/**
 * Trace-detail overlay - Spans tab: the gantt chart, its expand/collapse behaviour and each
 * span's three independent panels: attributes (kind, span id, issues, error, tags; opened by
 * the span name or track), a query panel (the statement plus its row count) and a logs panel
 * (that span's own log entries), each of the latter two opened by its own small button in
 * the row ("N query"/"N logs"), closed until asked for. Above the tree, the summary's hotspots,
 * each jumping to its row.
 *
 * Each span renders as one entry: its one-line row, then whichever of its three panels the
 * reader has opened, each built on its first open.
 * Entries are flat siblings carrying their depth, which is what the subtree toggle walks.
 *
 * This module writes only one geometry value of its own: an entry's depth, as the CSS custom
 * property --pk-gantt-depth. The name cell's indent, a panel's margin and the
 * indent guides' width are all calc()'d from it in trace-detail.css, so --pk-gantt-indent and
 * --pk-gantt-toggle there stay the one place those pixel values live. Bar positions and
 * marker offsets have no such shared formula and are written directly. Every one of these
 * writes goes through the CSSOM, never a style attribute in markup: a host page whose CSP
 * omits style-src 'unsafe-inline' drops the attribute form, which would flatten every row to
 * depth 0 and every bar to the left edge.
 */
import {el, button} from '../../shared/dom.js';
import {CALL_TYPES, callTypeOf, cssClass} from '../../shared/call-types.js';
import {callTypeIcon, callTypeLegend, pressedTypeOf, showPressed, toggled} from '../../shared/call-type-legend.js';
import {byKey, formatCount, formatDurationMs, formatTimelineTicks, instantMs} from '../../shared/format.js';
import {ISSUE_SEVERITIES, coloursDuration, issueBadgeVariant, issueSeverity, severityClass} from '../../shared/severity.js';
import {badge} from '../../shared/components.js';
import {copyableId} from '../../shared/copyable.js';
import {logEntry, stackTraceParts} from '../../shared/log-entry.js';
import {findSpan, spansOf, topLevelSpans, traceSpans} from '../../shared/trace-spans.js';
import {statementView} from '../statement-view.js';
import {rowStates} from '../call-type-filter.js';
import {formatTypes, parseTypes} from '../../shared/call-type-param.js';
import {spanTreeLink} from '../span-tree-link.js';
import {configurationNote, targetRows} from '../call-target-view.js';
import {systemName} from '../../shared/system-names.js';

const CALL_TYPES_BY_ID = new Map(CALL_TYPES.map(type => [type.id, type]));

// the details panel still names the OTel kind; colour, icon and legend run on the call type
const KIND_LABELS = {server: 'Server', client: 'Client', producer: 'Producer', consumer: 'Consumer', internal: 'Internal'};

// A span entry's panel builders by panel id. A trace of thousands of spans would otherwise
// build three hidden panels per row that the reader never opens.
const PANEL_BUILDERS = new WeakMap();

// What clears the call-type filter of the render an entry belongs to. revealRow is exported and
// handed only a row, so it reaches the render's filter, and through it the URL, from the entry.
const FILTER_CLEARERS = new WeakMap();

const SHOWN_ENTRY = '.pk-gantt-span:not(.pk-gantt-span--filtered-out)';

export function render(container, trace, context = {}) {
    // "?root=<spanId>" narrows the tab to one subtree. Scoped to this tab like every other
    // tab's params, so a tab round-trip widens it back out again (see url-state.js).
    const scopedRoot = context.filters?.root ? findSpan(trace, context.filters.root) : null;
    const tops = scopedRoot ? [scopedRoot] : topLevelSpans(trace);
    // the 1 keeps a zero-length trace from dividing by zero in every position below
    const totalDuration = (scopedRoot ? subtreeWindowMs(scopedRoot) : trace.summary.durationMs) || 1;
    const traceStart = startMs(scopedRoot || trace.summary);
    const ticks = formatTimelineTicks(totalDuration, {locale: context.locale});
    const presentTypes = new Set(tops.flatMap(top => Array.from(spansOf(top), callTypeOf)));
    // an unknown, repeated or absent "?type=" value selects nothing, so a stale link shows the whole tree
    let selectedTypes = parseTypes(context.filters?.type, presentTypes);

    const entries = el('div', {className: 'pk-gantt-rows', attrs: {id: 'pk-gantt-rows'}});
    const allDetailsToggle = button({className: 'pk-btn pk-btn--small pk-gantt-all-details', text: 'Show all details'});
    const legend = callTypeLegend(presentTypes);
    const filterStatus = el('div', {className: 'pk-gantt-filter-status', attrs: {role: 'status'}});
    container.replaceChildren(el('div', {className: 'pk-gantt'},
        hotspotList(trace.summary.hotspots, context.goToSpan, context.locale),
        el('div', {className: 'pk-gantt-toolbar'}, legend, allDetailsToggle),
        filterStatus,
        el('div', {className: 'pk-gantt-header'},
            el('div', {className: 'pk-gantt-header__name pk-label', text: 'Span'}),
            el('div', {className: 'pk-gantt-header__timeline'}, ...ticks.map(tick => el('span', {text: tick})))),
        entries));

    const display = {
        locale: context.locale,
        timeZone: context.timeZone,
        sqlStudioLink: context.sqlStudioLink,
        goToSpan: context.goToSpan,
        spanNames: new Map(Array.from(traceSpans(trace), span => [span.spanId, span.name])),
        logsBySpan: logsBySpan(trace.data.logs)
    };
    tops.forEach(top => renderSpanEntries(entries, top, 0, traceStart, totalDuration, display));

    // Collapsed by default: the subtree's work is not what the caller waited for, so it
    // starts out of the way. Reuses the subtree toggle rather than a second mechanism.
    // Skips the tab's own first entry: when "?root=" scopes the tab to the async entry
    // itself, that entry is what is being rendered, and collapsing it would open the
    // isolated view on nothing.
    const firstEntry = entries.firstElementChild;
    entries.querySelectorAll('.pk-gantt-span--async .pk-gantt-toggle').forEach(toggle => {
        if (toggle.closest('.pk-gantt-span') === firstEntry) return;
        if (toggle.getAttribute('aria-expanded') === 'true') toggleSubtree(toggle);
    });

    /** Marks each row as a match, context or filtered out in one pass, so open panels and the scroll position stay. */
    function applyTypeFilter() {
        const states = rowStates(tops, selectedTypes);
        // collapsed entries above the current one that no match has opened yet, outermost first
        const closedAbove = [];
        for (const entry of entries.children) {
            const state = states.get(entry.firstElementChild.dataset.spanId);
            entry.classList.toggle('pk-gantt-span--filtered-out', state === 'hidden');
            entry.classList.toggle('pk-gantt-span--context', state === 'context');

            const depth = Number(entry.dataset.depth);
            while (closedAbove.length && closedAbove.at(-1).depth >= depth) closedAbove.pop();
            // a match inside a collapsed subtree is shown by opening what is above it, as revealRow does
            if (state === 'match' && selectedTypes.size) closedAbove.splice(0).forEach(above => toggleSubtree(above.toggle));
            const collapsed = entry.querySelector('.pk-gantt-toggle[aria-expanded="false"]');
            if (collapsed) closedAbove.push({depth, toggle: collapsed});
        }
        showPressed(legend, selectedTypes);
        const matches = Array.from(states.values()).filter(state => state === 'match').length;
        filterStatus.textContent = selectedTypes.size ? `${matches} of ${states.size} spans match` : '';
        syncAllDetailsToggle(entries, allDetailsToggle);
    }

    /** Applies `types` and writes them to the URL, keeping the "?root=" that scopes the tab. */
    function selectTypes(types) {
        selectedTypes = types;
        applyTypeFilter();
        context.setFilters?.({
            ...(scopedRoot && {root: scopedRoot.spanId}),
            ...(types.size && {type: formatTypes(types)})
        });
    }

    applyTypeFilter();
    const clearTypeFilter = () => selectTypes(new Set());
    for (const entry of entries.children) FILTER_CLEARERS.set(entry, clearTypeFilter);

    legend.addEventListener('click', (e) => {
        const id = pressedTypeOf(e);
        if (id) selectTypes(toggled(selectedTypes, id));
    });

    allDetailsToggle.addEventListener('click', () => {
        const open = !allDetailsOpen(entries);
        panelToggles(entries).forEach(toggle => setPanelOpen(toggle, open));
        syncAllDetailsToggle(entries, allDetailsToggle);
    });

    entries.addEventListener('click', (e) => {
        const toggle = e.target.closest('.pk-gantt-toggle');
        if (toggle) {
            toggleSubtree(toggle);
            return;
        }

        // The query and logs toggles carry their own aria-controls straight to their own
        // panel; the name button and the track (the row's widest part, an event marker
        // keeps its own hover) share the attributes panel's.
        const directToggle = e.target.closest('.pk-gantt-name__toggle, .pk-span-query-toggle, .pk-span-logs-toggle');
        const trackClick = !directToggle && !e.target.closest('.pk-gantt-event-marker') && e.target.closest('.pk-gantt-track');
        const panelSwitch = directToggle || (trackClick && trackClick.closest('.pk-gantt-span').querySelector('.pk-gantt-name__toggle'));
        if (panelSwitch) {
            setPanelOpen(panelSwitch, panelSwitch.getAttribute('aria-expanded') !== 'true');
            syncAllDetailsToggle(entries, allDetailsToggle);
        }
    });
}

/**
 * Every shown span's panel-toggle button (attributes, query, logs) under `scope` - not the subtree
 * toggle, which carries no aria-controls, and not a span the call-type filter hides.
 */
function panelToggles(scope) {
    return Array.from(scope.querySelectorAll(`${SHOWN_ENTRY} .pk-gantt-name [aria-controls]`));
}

/** Opens or closes the panel `toggle` names, building it on first open, and keeps the entry's own open state - the row's hover tint - in step with its panels. */
function setPanelOpen(toggle, open) {
    toggle.setAttribute('aria-expanded', String(open));
    const entry = toggle.closest('.pk-gantt-span');
    const panel = panelOf(entry, toggle) ?? (open ? placePanel(entry, toggle) : null);
    panel?.classList.toggle('pk-span-panel--open', open);
    entry.classList.toggle('pk-gantt-span--open', panelToggles(entry).some(t => t.getAttribute('aria-expanded') === 'true'));
}

function panelOf(entry, toggle) {
    return entry.querySelector(`#${CSS.escape(toggle.getAttribute('aria-controls'))}`);
}

/** Builds the panel `toggle` names and puts it ahead of the panels of the toggles after it, so panels keep the row's order. */
function placePanel(entry, toggle) {
    const panel = PANEL_BUILDERS.get(entry)[toggle.getAttribute('aria-controls')]();
    const toggles = panelToggles(entry);
    const next = toggles.slice(toggles.indexOf(toggle) + 1).map(later => panelOf(entry, later)).find(Boolean) ?? null;
    entry.insertBefore(panel, next);
    return panel;
}

/** True once every panel that exists, on every span, is open - what "Hide all details" then offers to undo. */
function allDetailsOpen(entries) {
    return !entries.querySelector(`${SHOWN_ENTRY} .pk-gantt-name [aria-controls][aria-expanded="false"]`);
}

/** The label names what the next click does, so it reads true after a panel is opened or closed by hand. */
function syncAllDetailsToggle(entries, allDetailsToggle) {
    allDetailsToggle.textContent = allDetailsOpen(entries) ? 'Hide all details' : 'Show all details';
}

function toggleSubtree(toggle) {
    const expand = toggle.getAttribute('aria-expanded') === 'false';
    toggle.setAttribute('aria-expanded', String(expand));
    setSubtreeVisible(toggle.closest('.pk-gantt-span'), expand);
}

/**
 * Shows or hides every entry nested under `entry` - every following entry with a deeper
 * data-depth. Expanding leaves a collapsed descendant's own subtree hidden.
 */
function setSubtreeVisible(entry, expand) {
    const depth = Number(entry.dataset.depth);
    let next = entry.nextElementSibling;
    while (next && Number(next.dataset.depth) > depth) {
        next.style.display = expand ? '' : 'none';
        const collapsed = expand && next.querySelector('.pk-gantt-toggle[aria-expanded="false"]');
        next = collapsed ? nextOutsideSubtree(next) : next.nextElementSibling;
    }
}

function nextOutsideSubtree(entry) {
    const depth = Number(entry.dataset.depth);
    let next = entry.nextElementSibling;
    while (next && Number(next.dataset.depth) > depth) next = next.nextElementSibling;
    return next;
}

/**
 * Makes `row` visible for a cross-link: clears the call-type filter if it hides the row, then opens
 * every collapsed span above it.
 */
export function revealRow(row) {
    const entry = row.closest('.pk-gantt-span');
    if (entry.classList.contains('pk-gantt-span--filtered-out')) FILTER_CLEARERS.get(entry)();
    let depth = Number(entry.dataset.depth);
    for (let above = entry.previousElementSibling; above && depth > 0; above = above.previousElementSibling) {
        const aboveDepth = Number(above.dataset.depth);
        if (aboveDepth >= depth) continue;
        depth = aboveDepth;
        const collapsed = above.querySelector('.pk-gantt-toggle[aria-expanded="false"]');
        if (collapsed) toggleSubtree(collapsed);
    }
}

/** A span's start as epoch milliseconds, 0 for none: the falsy start the fallbacks below test for. */
function startMs(span) {
    return instantMs(span.startTime) || 0;
}

/** A subtree's own wall-clock window: a child can outlive its parent, which is why this exists. */
function subtreeWindowMs(span) {
    const end = Array.from(spansOf(span), member => startMs(member) + (member.durationMs || 0))
        .reduce((latest, memberEnd) => Math.max(latest, memberEnd));
    return Math.max(end - startMs(span), 0);
}

function spanKind(span) {
    const kind = (span.kind || 'internal').toLowerCase();
    return Object.hasOwn(KIND_LABELS, kind) ? kind : 'internal';
}

/** The display name of the system an SQL or data store span called, when the server read one. */
function systemOf(span, callType) {
    const system = callType.id === 'SQL' || callType.id === 'DATA_STORE' ? span.call?.system?.value : null;
    return system ? systemName(system) : null;
}

/** The spans with the most self time, largest first, as the summary names them; nothing without them. */
function hotspotList(hotspots, goToSpan, locale) {
    if (!hotspots?.length) return null;
    return el('div', {className: 'pk-gantt-hotspots'},
        el('span', {className: 'pk-label', text: 'Most self time'}),
        el('ol', {className: 'pk-gantt-hotspots__list'},
            ...hotspots.map(hotspot => el('li', {}, hotspotButton(hotspot, goToSpan, locale)))));
}

function hotspotButton(hotspot, goToSpan, locale) {
    const jump = button({className: 'pk-unbutton pk-gantt-hotspot', title: hotspot.name, attrs: {'data-span-id': hotspot.spanId}},
        el('span', {className: 'pk-gantt-hotspot__name', text: hotspot.name}),
        el('span', {className: 'pk-gantt-hotspot__self', text: formatDurationMs(hotspot.selfMs, {locale})}));
    // fresh elements on every render, so per-element listeners cannot pile up
    jump.addEventListener('click', () => goToSpan(hotspot.spanId));
    return jump;
}

function renderSpanEntries(container, span, depth, traceStart, totalDuration, display) {
    if (!span) return;
    const kind = spanKind(span);
    const callType = CALL_TYPES_BY_ID.get(callTypeOf(span));
    const attrsId = `pk-span-attrs-${span.spanId}`;
    const queryId = `pk-span-query-${span.spanId}`;
    const logsId = `pk-span-logs-${span.spanId}`;
    // the backend's verdict, read once per span: ERROR whenever the span failed. The name,
    // the bar and its accessible name all mark the span erroneous from this one flag rather
    // than re-deriving it.
    const hasError = span.status === 'ERROR';

    const entry = el('div', {className: `pk-gantt-span ${cssClass(callType.id)}${span.asyncEntry ? ' pk-gantt-span--async' : ''}`});
    entry.dataset.depth = depth;
    entry.style.setProperty('--pk-gantt-depth', depth);

    const row = el('div', {className: 'pk-gantt-row'});
    row.dataset.spanId = span.spanId;
    row.append(
        nameCell(span, callType, attrsId, queryId, logsId, hasError, display),
        track(span, traceStart, totalDuration, hasError),
        durationCell(span, totalDuration, display.locale));
    entry.append(row);
    PANEL_BUILDERS.set(entry, {
        [attrsId]: () => attrsPanel(span, kind, callType, attrsId, display),
        [queryId]: () => queryPanel(span, queryId, display),
        [logsId]: () => logsPanel(span, display, logsId)
    });
    container.appendChild(entry);

    // An async subtree is excluded from the trace's duration, so measuring its children
    // against that duration would put them off the end of the chart. They get their own
    // basis - the entry row itself keeps the trace's, or its bar would claim a start time
    // it does not have and report a share its siblings' column cannot be read against.
    const childrenStart = span.asyncEntry ? startMs(span) : traceStart;
    const childrenDuration = span.asyncEntry ? (subtreeWindowMs(span) || 1) : totalDuration;
    (span.children || []).forEach(child =>
        renderSpanEntries(container, child, depth + 1, childrenStart, childrenDuration, display));
}

/** A connection row names its pool, since a trace can hold connections to several. */
function displayName(span) {
    const name = span.name || 'unknown';
    return span.dataSource ? `${name} · ${span.dataSource}` : name;
}

function nameCell(span, callType, attrsId, queryId, logsId, hasError, display) {
    const hasChildren = span.children && span.children.length > 0;
    const name = displayName(span);
    const system = systemOf(span, callType);

    const cell = el('div', {className: 'pk-gantt-name'});
    cell.append(hasChildren
        ? button({className: 'pk-unbutton pk-icon-btn pk-gantt-toggle', attrs: {'aria-expanded': 'true', 'aria-label': 'Child spans'}})
        : el('span', {className: 'pk-gantt-toggle-spacer'}));
    cell.append(button({
        className: 'pk-unbutton pk-gantt-name__toggle' + (hasError ? ' pk-gantt-name__toggle--error' : ''),
        title: name,
        attrs: {
            'aria-expanded': 'false',
            'aria-controls': attrsId,
            'aria-label': `${name}, ${callType.label}${system ? `, ${system}` : ''}${hasError ? ', error' : ''}${span.asyncEntry ? ', background work' : ''}`
        }
    }, callTypeIcon(callType, system), el('span', {className: 'pk-gantt-name__text', text: name})));
    // aria-hidden: the name button's accessible name above already ends in ", error".
    if (hasError) {
        cell.append(el('span', {className: 'pk-span-error-chip', text: 'error', attrs: {'aria-hidden': 'true'}}));
    }
    // aria-hidden: the name button's accessible name above already ends in ", background work".
    if (span.asyncEntry) {
        cell.append(el('span', {
            className: 'pk-span-async-chip',
            text: 'background',
            title: 'Background work, excluded from this trace’s duration',
            attrs: {'aria-hidden': 'true'}
        }));
    }
    cell.append(...issueBadges(span.issues));
    // The backend decides what a query span is (DbSpans) and ships its masked statement as
    // span.statement - a batch is still one query, same as the Queries tab's own count - and the
    // row count of the result-set span it paired to this one (RowCounts) as span.rowCount.
    if (span.statement) {
        cell.append(panelToggleButton('pk-span-query-toggle', queryId, queryToggleLabel(span, display.locale)));
    }
    const logCount = display.logsBySpan.get(span.spanId)?.length ?? 0;
    if (logCount > 0) {
        cell.append(panelToggleButton('pk-span-logs-toggle', logsId, formatCount(logCount, 'log', {locale: display.locale})));
    }
    return cell;
}

/** "1 query" alone, or with the paired result set's row count - null (unparsed) leaves it off rather than claiming zero. */
function queryToggleLabel(span, locale) {
    const query = formatCount(1, 'query');
    return span.rowCount == null ? query : `${query}, ${formatCount(span.rowCount, 'result row', {locale})}`;
}

/** A row's toggle for its query or logs panel: the label plus a chevron (components.css's .pk-btn--expand) that flips when the panel opens. */
function panelToggleButton(className, panelId, label) {
    return button({
        className: `pk-btn pk-btn--small pk-btn--expand ${className}`,
        text: label,
        attrs: {'aria-expanded': 'false', 'aria-controls': panelId, 'aria-label': `${label} for this span`}
    });
}

function track(span, traceStart, totalDuration, hasError) {
    const spanStart = startMs(span) || traceStart;
    const spanDuration = span.durationMs || 0;
    // Clipped to the track at both ends: an async entry's own bar is measured against a trace
    // duration its work is excluded from, so it can start or end past the right edge, and a bar
    // drawn outside the track claims a place the chart cannot show.
    const left = Math.min(Math.max(((spanStart - traceStart) / totalDuration) * 100, 0), 100);
    // the 0.5% floor only keeps the bar itself visible; the duration cell reports the raw share
    const width = Math.max(Math.min((spanDuration / totalDuration) * 100, 100 - left), 0.5);

    const bar = el('div', {className: `pk-gantt-bar${hasError ? ' pk-gantt-bar--error' : ''}`});
    bar.style.left = `${left}%`;
    bar.style.width = `${width}%`;

    return el('div', {className: 'pk-gantt-track'}, bar,
        ...(span.events || []).filter(event => event.timestamp).map(event => eventMarker(event, traceStart, totalDuration)));
}

function eventMarker(event, traceStart, totalDuration) {
    const eventTimeMs = instantMs(event.timestamp);
    const left = Math.max(0, Math.min(100, ((eventTimeMs - traceStart) / totalDuration) * 100));

    const marker = button({className: 'pk-unbutton pk-gantt-event-marker', attrs: {'aria-label': `Event: ${event.name}`}},
        el('span', {className: 'pk-gantt-event-tooltip', text: event.name, attrs: {'aria-hidden': 'true'}}));
    marker.style.left = `${left}%`;
    return marker;
}

function durationCell(span, totalDuration, locale) {
    // the backend's own verdict on this span's latency, where it raised an issue
    const severity = issueSeverity(span.issues);

    return el('span', {
        className: 'pk-gantt-duration' + (severity ? ` ${severityClass(severity)}` : ''),
        text: durationText(span, totalDuration, {locale})
    });
}

/**
 * A span's duration, its share of the chart and, where its self time is shorter, its self
 * time. SLOW and VERY_SLOW judge the self time, so the colour follows it.
 */
export function durationText(span, totalDuration, {locale} = {}) {
    const pct = Math.min(100, Math.round(((span.durationMs || 0) / totalDuration) * 100));
    const text = `${formatDurationMs(span.durationMs, {locale})} · ${pct}%`;
    return span.selfMs != null && span.selfMs < (span.durationMs || 0)
        ? `${text} · self ${formatDurationMs(span.selfMs, {locale})}`
        : text;
}

/**
 * Only SLOW, VERY_SLOW and SLOW_QUERY say how long the span took and colour its duration; every
 * other issue gets a badge here. A span repeating several statements raises one issue per statement,
 * so each type gets one badge whose title lists its issues, and the name keeps its room.
 */
function issueBadges(issues) {
    const byType = Map.groupBy((issues || []).filter(issue => !coloursDuration(issue)), issue => issue.type);
    return [...byType.values()].map(sameType => badge(issueLabel(sameType[0]), issueBadgeVariant(worstSeverity(sameType)),
        {title: sameType.map(issue => issue.message).join('\n')}));
}

/** ISSUE_SEVERITIES runs in the enum's order, mildest first; a word it does not know ranks below all. */
function worstSeverity(issues) {
    return issues.map(issue => issue.severity)
        .reduce((worst, severity) => (ISSUE_SEVERITIES.indexOf(severity) > ISSUE_SEVERITIES.indexOf(worst) ? severity : worst));
}

/** REPEATED_QUERY reads REPEATED QUERY, the way the overlay's other badges spell a verdict. */
function issueLabel(issue) {
    return issue.type.replaceAll('_', ' ');
}

/**
 * A span's details in two sections, opened by its name or track: what Peekaboot made of it (call
 * type, target, issues) and what the span itself recorded (kind, id, exception, tags). The
 * backend already keeps the statement tags out (they arrive as span.statement, shown in queryPanel
 * instead), and events sit on the track.
 */
function attrsPanel(span, kind, callType, attrsId, display) {
    return el('div', {className: 'pk-span-panel pk-span-panel--attrs', attrs: {id: attrsId}},
        detailsSection(`pk-span-reading-${span.spanId}`, "Peekaboot's reading",
            readingHead(span, callType),
            callTargetList(span, callType.id),
            issueList(span.issues, display)),
        detailsSection(`pk-span-recorded-${span.spanId}`, 'Recorded on the span',
            el('div', {className: 'pk-span-details__head'},
                el('span', {className: 'pk-span-details__kind', text: `${KIND_LABELS[kind]} span`}),
                copyableId(span.spanId, {label: 'spanId'})),
            errorSection(span),
            tagList(span.tags)));
}

function detailsSection(headingId, title, ...content) {
    return el('section', {className: 'pk-span-section', attrs: {'aria-labelledby': headingId}},
        el('h3', {className: 'pk-label', text: title, attrs: {id: headingId}}),
        ...content);
}

/** The call type's label, and the method of an outgoing HTTP call. */
function readingHead(span, callType) {
    const method = callType.id === 'OUTGOING' ? span.call?.method?.value : null;
    return el('div', {className: 'pk-span-details__head pk-span-details__head--type'},
        el('span', {className: 'pk-span-details__type', text: callType.label}),
        method ? el('span', {className: 'pk-span-details__method', text: method}) : null);
}

function callTargetList(span, callTypeId) {
    const rows = targetRows(callTypeId, span.call);
    if (rows.length === 0) return null;
    return el('dl', {className: 'pk-call-target'},
        ...rows.map((row, rowIndex) => el('div', {className: 'pk-call-target__row'},
            el('dt', {className: 'pk-call-target__label', text: row.label}),
            el('dd', {className: 'pk-call-target__value'},
                ...row.parts.map((part, partIndex) => el('div', {className: 'pk-call-target__part'},
                    part.text,
                    part.origin === 'CONFIGURATION'
                        ? configurationMarker(`pk-call-note-${span.spanId}-${rowIndex}-${partIndex}`, configurationNote(callTypeId))
                        : null))))));
}

/** The marker names where the value came from; its explanation shows on hover and focus, like an event marker's name. */
function configurationMarker(noteId, note) {
    return el('span', {className: 'pk-call-target__origin'},
        button({className: 'pk-unbutton pk-call-target__marker', attrs: {'aria-describedby': noteId}, text: 'from configuration'}),
        el('span', {className: 'pk-call-target__note', text: note, attrs: {id: noteId, role: 'tooltip'}}));
}

/** Every issue on the span with its sentence, which names the value the badge or the duration colour stands for, and a link to each call the issue names. */
function issueList(issues, display) {
    if (!issues?.length) return null;
    return el('ul', {className: 'pk-span-issues', attrs: {'aria-label': 'Issues'}},
        ...issues.map(issue => el('li', {className: 'pk-span-issues__item'},
            badge(issueLabel(issue), issueBadgeVariant(issue.severity)),
            el('span', {className: 'pk-span-issues__message', text: issue.message}),
            ...(issue.callSpanIds || []).map(id => spanTreeLink(id, display.goToSpan,
                `Show ${display.spanNames.get(id) || id} in the span tree`)))));
}

/**
 * An anonymous exception class has no name to serve, and one thrown without a message leaves
 * only its stack trace. That trace is still worth showing, and an empty danger line above it
 * would claim a heading with nothing in it.
 */
function errorSection(span) {
    const exception = span.exception;
    if (!exception || (!exception.type && !exception.message && !exception.stackTrace)) return null;
    const heading = exception.type || exception.message
        ? el('div', {className: 'pk-span-details__error'},
            exception.type ? el('div', {className: 'pk-span-details__error-class', text: exception.type}) : null,
            exception.message ? el('div', {className: 'pk-span-details__error-message', text: exception.message}) : null)
        : null;
    return el('div', {className: 'pk-span-details__exception'}, heading, ...stackTraceParts(exception));
}

/** The statement (statement-view.js), plus the row count of the result-set span RowCounts paired to it - opened by the row's query toggle. */
function queryPanel(span, queryId, {locale, sqlStudioLink}) {
    return el('div', {className: 'pk-span-panel pk-span-panel--query', attrs: {id: queryId}},
        span.rowCount != null ? el('span', {className: 'pk-span-row-count', text: formatCount(span.rowCount, 'row', {locale})}) : null,
        statementView(span.statement, span, {locale, action: sqlStudioLink?.(span.spanId)}));
}

/** The span's logs as the Logs tab shows them, stack trace included, from the trace's flat list the row's toggle counts. Opened by that toggle. */
function logsPanel(span, display, logsId) {
    const logs = display.logsBySpan.get(span.spanId);
    const dateOptions = {locale: display.locale, timeZone: display.timeZone};
    return el('div', {className: 'pk-span-panel pk-span-panel--logs', attrs: {id: logsId}},
        ...logs.map(log => logEntry(log, dateOptions)));
}

function logsBySpan(logs) {
    const bySpan = new Map();
    (logs || []).forEach(log => {
        if (!bySpan.has(log.spanId)) bySpan.set(log.spanId, []);
        bySpan.get(log.spanId).push(log);
    });
    return bySpan;
}

/** Full keys, since short ones collide (db.system.name, jdbc.datasource.name), in key order (byKey), since the backend's map has none. */
function tagList(tags) {
    const entries = Object.entries(tags || {}).sort(byKey);
    if (entries.length === 0) return null;
    return el('dl', {className: 'pk-span-tags'},
        ...entries.flatMap(([key, value]) => [
            el('dt', {className: 'pk-span-tags__key', text: key}),
            el('dd', {className: 'pk-span-tags__value', text: String(value)})
        ]));
}
