/**
 * Peekaboot trace-detail overlay.
 *
 * Loaded two ways:
 *  - lazily, via toolbar.js's `await import('../trace-detail/trace-detail.js')`;
 *  - eagerly, via dashboard/main.js's static import.
 * Both call the named `openTraceDetail`/`closeTraceDetail` exports; the dashboard also asks
 * `shownTraceTarget` what is open.
 *
 * This file holds only the shell (open/close, the chrome, tab wiring); each tab's
 * rendering lives in its own module under tabs/ - adding a tab means adding one file.
 */
import {el, button} from '../shared/dom.js';
import {formatDurationMs, formatNumber} from '../shared/format.js';
import {severityClass} from '../shared/severity.js';
import {statusLabel, statusVariant} from '../shared/http-status.js';
import {jumpTo} from '../shared/jump.js';
import {rootActionIcon, rootActionLabel} from '../shared/root-actions.js';
import {bindTheme} from '../shared/theme.js';
import {attachSharedStyles} from '../shared/shadow-styles.js';
import {registerBundledFonts} from '../shared/fonts.js';
import {createClient, BASE_PATH} from '../shared/api.js';
import {badge, tabStrip} from '../shared/components.js';
import {copyableId, bindCopyables} from '../shared/copyable.js';
import {isRouteId} from '../shared/url-state.js';
import {spanTreeLink} from './span-tree-link.js';
import {sqlStudioLink} from './sql-studio-link.js';
import {inProgressBadge, interruptedBadge, isSlowTrace, slowBadge, truncatedBadge} from '../shared/trace-stats.js';
import * as request from './tabs/request.js';
import * as spans from './tabs/spans.js';
import * as queries from './tabs/queries.js';
import * as logs from './tabs/logs.js';

// label/count feed the tab strip built in wireTabs() below - label becomes each
// button's text, count (when present) the small badge next to it. The counts are the
// summary's, the same numbers the Traces tab and the toolbar show. hideZero drops a badge that
// would read 0, which for Queries is a trace with no SQL. narrowedBy names the params
// that leave a part of the tab out.
const TABS = [
    {id: 'request', label: 'Request', render: request.render},
    {id: 'spans',   label: 'Spans',   render: spans.render,   count: t => t.summary.counts.spans, narrowedBy: ['root', 'type']},
    {id: 'queries', label: 'Queries', render: queries.render, count: t => t.summary.counts.queries.count, hideZero: true},
    {id: 'logs',    label: 'Logs',    render: logs.render,    count: t => t.summary.counts.logs.count, narrowedBy: ['q', 'level', 'span']}
];

let escHandler = null;
let onCloseCallback = null;
let themeUnwatch = null;
let previouslyFocusedElement = null;
let currentSession = 0;
let inertedSiblings = [];
let shownTarget = null;

/**
 * Makes everything except the overlay host inert while the dialog is open.
 *
 * aria-modal="true" already tells assistive tech to ignore the rest of the page, but it
 * does nothing for a sighted keyboard user: Tab would still walk out of the dialog into
 * the page behind it. `inert` removes those subtrees from focus order and the a11y tree
 * for real, which is a focus trap without hand-rolled Tab cycling - and it correctly
 * covers the dev toolbar, which is a sibling host on document.body, not part of the page.
 */
function setBackgroundInert(overlayHost) {
    inertedSiblings = Array.from(document.body.children)
            .filter(child => child !== overlayHost && !child.inert);
    inertedSiblings.forEach(child => { child.inert = true; });
}

function releaseBackgroundInert() {
    inertedSiblings.forEach(child => { child.inert = false; });
    inertedSiblings = [];
}

/**
 * The truly-focused element, descending through open shadow roots. document.activeElement
 * only ever returns the outermost shadow host on the path to focus - both the toolbar and
 * this overlay live in their own shadow roots, so restoring focus to the overlay's invoker
 * (usually the toolbar's button) requires walking down to the actual focused leaf.
 */
function deepActiveElement() {
    let element = document.activeElement;
    while (element && element.shadowRoot && element.shadowRoot.activeElement) {
        element = element.shadowRoot.activeElement;
    }
    return element;
}

/** An Escape something inside the overlay already handled, a popover closing itself say, is not also a close. */
function closeOnEscape(event) {
    if (event.key !== 'Escape' || event.defaultPrevented) return;
    event.stopPropagation();
    closeTraceDetail();
}

/**
 * What the open overlay shows, as {traceId, subview, params}: the target it opened on, moved
 * along by its own tab switches and filter changes. Null while closed. The dashboard compares
 * a URL against it to tell a navigation to somewhere new from one that re-states this.
 */
export function shownTraceTarget() {
    return shownTarget;
}

/**
 * options: basePath (the toolbar's server-provided one, which also says that the page is not the
 * dashboard; the dashboard's own by default),
 * urlState (see main.js's buildTraceUrlState), onClose, and the dashboard's display
 * settings - locale, timeZone and the /api/features payload. The toolbar passes its own
 * readLocaleSetting() read for locale and the thresholds its data blob carries as features;
 * timeZone stays dashboard-only and falls back to the browser's own time zone.
 */
export function openTraceDetail(traceId, options = {}) {
    // Captured before removeOverlay() below, which restores focus to whatever a prior
    // open() left behind - that would otherwise clobber the element we want to return to.
    const invokingElement = deepActiveElement();
    // Not closeTraceDetail(): its onClose would rewrite the URL the caller wrote for this target.
    removeOverlay();

    shownTarget = {traceId, subview: options.urlState?.initial?.subview ?? null, params: options.urlState?.initial?.params ?? {}};
    previouslyFocusedElement = invokingElement;
    onCloseCallback = options.onClose || null;
    currentSession += 1;
    const session = currentSession;

    const basePath = options.basePath || BASE_PATH;
    registerBundledFonts(basePath);

    // data-trace-id: the UI tests wait on it to tell one open from the next; everything else
    // of the overlay sits inside the shadow root.
    const overlayHost = el('div', {attrs: {id: 'peekaboot-trace-overlay', 'data-trace-id': traceId}});
    // An inline style, not a `:host` rule in trace-detail.css: attachSharedStyles() links
    // that sheet asynchronously, and a CSS-only rule would leave the host collapsed to
    // zero size until it lands. The CSSOM write applies the instant the element exists.
    //
    // The z-index is the toolbar's own (toolbar.css `:host`) and is not optional: this host
    // is appended to document.body, so without one it stacks at `auto` and any host page
    // chrome that stacks above the page flow - Bulma's .navbar at 30, Bootstrap's
    // .fixed-top at 1030 - paints over the overlay and takes its clicks. Equal to the
    // toolbar's rather than above it: appended later, it already wins the tie.
    overlayHost.style.cssText = 'position:fixed;inset:0;z-index:2147483647;';
    document.body.appendChild(overlayHost);
    setBackgroundInert(overlayHost);
    // Bound here rather than in render(): from this line on the page behind is inert, and a
    // reader waiting out the trace fetch (or looking at the error state) must be able to
    // leave. The host listener dies with the host; closeTraceDetail() unbinds the other.
    overlayHost.addEventListener('keydown', closeOnEscape);
    // Focus falls to the body when a focused control is removed, when a click lands on
    // something unfocusable, and when the invoker turns inert. Escape there still means the
    // overlay; anything live outside it, a top-layer popover say, keeps its own. Captured, so
    // the page's own document listeners never see an Escape the overlay took.
    escHandler = event => {
        if (event.target === document.body) closeOnEscape(event);
    };
    document.addEventListener('keydown', escHandler, {capture: true});

    const shadow = overlayHost.attachShadow({mode: 'open'});
    themeUnwatch = bindTheme(overlayHost);
    // attachSharedStyles keeps the host visibility:hidden until its <link> sheets settle;
    // an element under a visibility:hidden ancestor cannot take focus, so the eventual
    // render() -> container.focus() call must wait for this to resolve too, not just the
    // trace fetch - see the Promise.all in fetchAndRender.
    const styleReady = attachSharedStyles(shadow, overlayHost, basePath, `${basePath}/ui/trace-detail/trace-detail.css`);

    const content = el('div', {}, el('div', {className: 'pk-overlay'},
        el('div', {className: 'pk-overlay__loading', text: 'Loading trace data...'})));
    shadow.appendChild(content);

    const display = {
        locale: options.locale,
        timeZone: options.timeZone,
        features: options.features,
        sqlStudioLink: options.features?.sqlStudio
            ? spanId => sqlStudioLink(traceId, spanId, options.basePath ? `${options.basePath}/` : null)
            : undefined
    };
    fetchAndRender(content, traceId, {basePath, session, styleReady, urlState: options.urlState, display});
}

export function closeTraceDetail() {
    removeOverlay();
    if (onCloseCallback) {
        const callback = onCloseCallback;
        onCloseCallback = null;
        callback();
    }
}

/** Takes the overlay off the page and gives focus back, without telling its opener. */
function removeOverlay() {
    // Invalidates any fetchAndRender() still in flight from the overlay just removed, so
    // it cannot re-render into a detached node.
    currentSession += 1;
    shownTarget = null;
    const existing = document.getElementById('peekaboot-trace-overlay');
    if (existing) {
        existing.remove();
    }
    // Before restoring focus below: the invoker is out in the page, which is still inert
    // at this point, and focus() on an inert element is a no-op.
    releaseBackgroundInert();
    if (escHandler) {
        document.removeEventListener('keydown', escHandler, {capture: true});
        escHandler = null;
    }
    if (themeUnwatch) {
        themeUnwatch();
        themeUnwatch = null;
    }
    if (previouslyFocusedElement && typeof previouslyFocusedElement.focus === 'function') {
        previouslyFocusedElement.focus();
    }
    previouslyFocusedElement = null;
}

async function fetchAndRender(content, traceId, {basePath, session, styleReady, urlState, display}) {
    const client = createClient({basePath});
    try {
        const [trace] = await Promise.all([client.get(`/api/traces/${traceId}`), styleReady]);
        // A newer open() superseded this one while the request was in flight.
        if (session !== currentSession) return;
        render(content, trace, urlState, display);
    } catch (error) {
        if (session !== currentSession) return;
        // Not a full dialog (no focus-in) - consistent with the loading state, which never
        // was one either - but this screen is reachable and has a working control, so it
        // needs a role and a name at minimum for a screen-reader user to know what landed
        // on the page. Escape closes it, bound since the open.
        const close = button({className: 'pk-btn', text: 'Close'});
        close.addEventListener('click', closeTraceDetail);
        content.replaceChildren(el('div', {
            className: 'pk-overlay',
            attrs: {role: 'alertdialog', 'aria-modal': 'true', 'aria-label': 'Failed to load trace'}
        }, el('div', {className: 'pk-overlay__error'}, `Failed to load trace: ${error.message}`, el('br'), el('br'), close)));
    }
}

function render(content, trace, urlState, display) {
    // The header's cause link jumps through the tabs, which are wired after the header is built.
    let goToSpan = () => {};
    const container = el('div', {
        className: 'pk-overlay',
        attrs: {role: 'dialog', 'aria-modal': 'true', 'aria-labelledby': 'pk-overlay-title', tabindex: '-1'}
    }, el('div', {className: 'pk-overlay__container'},
        header(trace, spanId => goToSpan(spanId), display.locale),
        el('div', {className: 'pk-tabs'}),
        // In the tab order: it scrolls, and a tab such as Request has no control for the keyboard to scroll it by.
        el('div', {className: 'pk-overlay__content', attrs: {id: 'pk-tab-content', tabindex: '0'}})));
    content.replaceChildren(container);
    // On the dialog, which outlives every re-render below: aria-modal hides a live region outside it from a screen reader.
    bindCopyables(container);

    container.querySelector('.pk-overlay__close').addEventListener('click', closeTraceDetail);

    const tabs = wireTabs(container, trace, urlState, display);
    goToSpan = tabs.goToSpan;

    // Move focus into the dialog. No single interior control is the obvious "first" one
    // given the tab strip + header controls, so the dialog itself (a real ARIA APG
    // fallback) takes focus; closeTraceDetail() restores it to the invoker.
    container.focus();
    // After the dialog takes focus, so focus ends on the linked row.
    tabs.landOnLinkedSpan();
}

function header(trace, goToSpan, locale) {
    const {summary, data} = trace;
    const rootSpan = data.rootSpan || {};
    const httpExchange = data.httpExchange || {};
    const req = httpExchange.request || {};
    const res = httpExchange.response || {};
    // Prefer httpExchange data (toolbar-only), then the summary the server read off the
    // root span's tags - it knows every convention's names, this module does not; null
    // (not a placeholder string) for a trace with no HTTP request at all, so the title
    // falls back to the root-action label.
    const summaryRequest = summary.request || {};
    const method = req.method || summaryRequest.method || null;
    const path = req.path || summaryRequest.path || rootSpan.label || '-';
    const status = res.status || summaryRequest.statusCode;

    const title = el('h2', {className: 'pk-overlay__title', attrs: {id: 'pk-overlay-title'}},
        el('span', {className: 'pk-overlay__title-icon', text: rootActionIcon(summary.rootActionType), attrs: {'aria-hidden': 'true'}}),
        el('span', {className: 'pk-overlay__title-method', text: method ?? rootActionLabel(summary.rootActionType)}),
        el('span', {className: 'pk-overlay__title-path', text: path, title: path}),
        el('span', {className: 'pk-overlay__title-traceid'}, copyableId(summary.traceId, {label: 'traceId'})));

    // The trace's own SLOW verdict, the one the Traces tab's badge and the Slow bucket follow.
    const slow = isSlowTrace(summary);
    const meta = el('div', {className: 'pk-overlay__meta'},
        el('span', {
            className: 'pk-overlay__duration' + (slow ? ` ${severityClass('slow')}` : ''),
            text: formatDurationMs(summary.durationMs, {locale})
        }),
        badge(statusLabel(status), statusVariant(status)),
        completionBadge(summary),
        slow ? slowBadge() : null,
        summary.counts.droppedSpans > 0 ? truncatedBadge() : null);

    return el('div', {className: 'pk-overlay__header'},
        button({className: 'pk-unbutton pk-overlay__close', text: '×', title: 'Close', attrs: {'aria-label': 'Close trace details'}}),
        el('div', {className: 'pk-overlay__header-main'}, title, meta, causeLine(summary.cause, goToSpan)));
}

/** A trace still waiting for its root says so; one whose application stopped first says that instead. */
function completionBadge(summary) {
    if (summary.outcome === 'INTERRUPTED') return interruptedBadge();
    return summary.complete ? null : inProgressBadge();
}

/** Where to start reading a failed trace, as the summary names it: the failure, the application frame it came from, and a jump to its span. */
function causeLine(cause, goToSpan) {
    const failure = [cause?.type, cause?.message].filter(Boolean).join(': ');
    if (!failure) return null;
    return el('div', {className: 'pk-overlay__cause'},
        el('span', {className: 'pk-label', text: 'Cause'}),
        el('span', {className: 'pk-overlay__cause-text', text: failure}),
        cause.applicationFrame ? el('span', {className: 'pk-overlay__cause-frame', text: `at ${cause.applicationFrame}`}) : null,
        cause.spanId ? spanTreeLink(cause.spanId, goToSpan, 'Show the span the cause is on') : null);
}

/**
 * Builds the tab strip and renders the initial tab. The cross-link back to a span's row
 * (goToSpan, from the Queries and Logs tabs) rides along on the view object every tab
 * receives, so a tab can reach it without a hand-off channel of its own - as do the
 * display settings (locale, timeZone, features) the tabs format and colour by, and sqlStudioLink,
 * which builds a query's link to the SQL Studio tab where the application has one.
 * Returns goToSpan, which the header's cause link takes too, and landOnLinkedSpan, which
 * takes a "?span=" deep link to its row.
 */
function wireTabs(container, trace, urlState, display) {
    const tabContent = container.querySelector('#pk-tab-content');

    // Deep-linked into a specific subview (e.g. "#traces/<id>/logs?level=WARN") when the
    // hash names one of this overlay's own tabs; falls back to Spans for a bare
    // "#traces/<id>" link and for callers with no urlState at all (the dev toolbar).
    const initialTab = TABS.some(t => t.id === urlState?.initial?.subview) ? urlState.initial.subview : 'spans';

    // Params are scoped to the deepest view (this tab), so a tab switch always starts
    // that tab's filters empty - see url-state.js's push/replace rule. Only the tab
    // restored from the URL at open time seeds its filters from urlState.initial.params.
    // Every move inside the overlay goes through here, so shownTraceTarget() follows the reader.
    const navigate = (tabId, params) => {
        shownTarget = {...shownTarget, subview: tabId, params};
        urlState?.update(tabId, params);
    };

    const tabView = (tabId, filters) => ({
        ...display,
        filters,
        setFilters: next => navigate(tabId, next),
        goToSpan
    });

    // tabStrip's click listener re-fires onSelect even when the clicked tab is already
    // selected (it only tracks aria-selected, not "did the tab actually change") - without
    // this guard, re-clicking the active tab would wipe its own filters/URL for nothing.
    let activeTabId = initialTab;
    let tabApi;

    // By tab id, what the reader left behind: the rendered nodes and the scroll position. The nodes
    // are kept because a fresh render closes every panel, and the position would name another row.
    const leftTabs = new Map();

    /** A narrowed tab is forgotten: its filters go with the switch, so it comes back as another list. */
    function leaveActiveTab() {
        const {narrowedBy = []} = TABS.find(tab => tab.id === activeTabId);
        if (narrowedBy.some(param => shownTarget.params[param])) {
            leftTabs.delete(activeTabId);
            return;
        }
        leftTabs.set(activeTabId, {nodes: Array.from(tabContent.childNodes), left: tabContent.scrollLeft, top: tabContent.scrollTop});
    }

    /**
     * Shows `tabId` as the reader left it, or else rendered with its filters empty and at its top,
     * and records the switch; the strip and the cross-link jumps both switch through here.
     */
    function switchTo(tabId) {
        leaveActiveTab();
        activeTabId = tabId;
        navigate(tabId, {});
        const leftTab = leftTabs.get(tabId);
        if (leftTab) {
            tabContent.replaceChildren(...leftTab.nodes);
        } else {
            renderTabContent(tabContent, tabId, trace, tabView(tabId, {}));
        }
        tabContent.scrollTo(leftTab?.left ?? 0, leftTab?.top ?? 0);
    }

    /**
     * Cross-link jumps between the overlay's own tabs (Queries -> Spans, Logs -> Spans):
     * switch the tab exactly as the strip would (silent select, urlState.update with empty
     * params - the target tab starts unfiltered, same as a manual switch), then open whatever
     * collapsed subtree hides the target (`reveal`), scroll to it, move keyboard focus onto it
     * (the clicked link's own markup was just replaced, so focus would otherwise fall back to
     * the shadow host) and mark it with a temporary highlight so the eye lands where focus went.
     */
    function jumpToElement(tabId, selector, reveal) {
        tabApi.select(tabId, {silent: true});
        switchTo(tabId);
        const target = tabContent.querySelector(selector);
        if (!target) {
            // nothing to land on (e.g. a truncated trace) - focus the tab button instead
            tabApi.select(tabId, {silent: true, focus: true});
            return;
        }
        land(target, reveal);
    }

    /** Opens what hides `target`, then jumps to it. */
    function land(target, reveal) {
        reveal(target);
        jumpTo(target);
    }

    const spanRowSelector = spanId => `.pk-gantt-row[data-span-id="${CSS.escape(spanId)}"]`;

    function goToSpan(spanId) {
        jumpToElement('spans', spanRowSelector(spanId), spans.revealRow);
    }

    /**
     * "#traces/<id>/spans?span=<spanId>": lands on that span's row once the tab is drawn. It does not
     * switch tabs. It writes the URL only to clear a call-type filter that hides the span, which keeps
     * "?root=" and drops "span"; otherwise the link stays as opened. A span the (possibly
     * root-scoped) tab does not hold opens the trace as if the link had none.
     */
    function landOnLinkedSpan() {
        const spanId = urlState?.initial?.params?.span;
        if (initialTab !== 'spans' || !isRouteId(spanId)) return;
        const row = tabContent.querySelector(spanRowSelector(spanId));
        if (row) land(row, spans.revealRow);
    }

    tabApi = tabStrip(container.querySelector('.pk-tabs'), TABS.map(tab => ({
        id: tab.id,
        label: tab.label,
        count: badgeCount(tab, trace, display.locale)
    })), {
        onSelect: tabId => {
            if (tabId !== activeTabId) switchTo(tabId);
        },
        initial: initialTab,
        panel: tabContent
    });

    renderTabContent(tabContent, initialTab, trace, tabView(initialTab, urlState?.initial?.params || {}));
    return {goToSpan, landOnLinkedSpan};
}

function badgeCount(tab, trace, locale) {
    if (!tab.count) return undefined;
    const count = tab.count(trace);
    return tab.hideZero && count === 0 ? undefined : formatNumber(count, {locale});
}

function renderTabContent(container, tabId, trace, view) {
    const tab = TABS.find(t => t.id === tabId);
    if (tab) tab.render(container, trace, view);
}
