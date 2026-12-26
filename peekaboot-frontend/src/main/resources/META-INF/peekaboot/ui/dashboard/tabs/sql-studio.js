/**
 * The "SQL Studio" tab: one statement typed by the reader, run or explained on the application's
 * own connection pool.
 *
 * The data sources and their pools come from the tab's own endpoint, on the self-fetching-tab.js
 * contract, with every refresh and after every statement. Neither touches the editor or the
 * result. A statement outlives a refresh and a tab switch: only its own answer ends it.
 *
 * `#sql-studio?trace=<id>&span=<id>` puts a captured query into the editor and runs nothing. It
 * asks before it replaces another statement. The URL never holds the statement, so no link can
 * bring one that this application did not run.
 */
import {badge, disclosure, emptyState, loadingBlock} from '../../shared/components.js';
import {bindCopyables} from '../../shared/copyable.js';
import {button, el} from '../../shared/dom.js';
import {formatNumber} from '../../shared/format.js';
import {keyedChildren, renderIfChanged} from '../../shared/keyed.js';
import {selfFetchingTab} from '../../shared/self-fetching-tab.js';
import {idleLevelVariant} from '../../shared/severity.js';
import {isRouteId, replaceAppHash} from '../../shared/url-state.js';
import {dataSourceCard, unreadDataSourceCard} from '../data-source-card.js';
import {createHistory} from '../sql-studio/history.js';
import {planView} from '../sql-studio/plan-view.js';
import {resultGrid} from '../sql-studio/result-grid.js';
import {capturedStatement, openingNote} from '../sql-studio/statement-from-trace.js';
import {createStudioApi, failureText} from '../sql-studio/studio-api.js';

export const id = 'sql-studio';

const LEVEL_LABELS = Object.freeze({OK: 'OK', LOW: 'Low', EXHAUSTED: 'Exhausted'});

/** The products some statement cannot be explained on, as their makers write them. */
const PRODUCT_NAMES = Object.freeze({
    MYSQL: 'MySQL', MARIADB: 'MariaDB', ORACLE: 'Oracle', SQLSERVER: 'SQL Server',
    HSQLDB: 'HSQLDB', DERBY: 'Derby', SQLITE: 'SQLite'
});

const STARTS_WITH_A_CHANGE = /^\s*(insert|update|delete|replace)\b/i;

/** A whole first word that is neither SELECT nor WITH. A text that starts with a comment is the server's to judge. */
const STARTS_WITHOUT_SELECT = /^[\s({]*(?!(?:select|with)\b)[a-z]\w*\W/i;

const HISTORY_ENTRY_LENGTH = 300;

/** How long Run ignores a press after a statement ended: it was Cancel until then, and one may be on its way. */
const LATE_CANCEL_MS = 500;

/** A finger does not hit the same spot twice. */
const DOUBLE_TAP_PX = 20;
const DOUBLE_TAP_MS = 400;

export function isAvailable(data, features) {
    return Boolean(features?.sqlStudio);
}

/** Why Explain is off for this statement, or null: the server knows better in every other case. */
export function explainRefusal({product, explain, explainsChanges}, sql) {
    const name = PRODUCT_NAMES[product] ?? product;
    if (explain === 'NONE') return `Explain is not available for ${name}.`;
    if (!explainsChanges && STARTS_WITH_A_CHANGE.test(sql)) {
        return `${name} explains only SELECT here, because Explain runs read-only.`;
    }
    return null;
}

/** Why real timings are off for a statement that can be explained, or null: the server knows better in every other case. */
export function timingsRefusal(sql) {
    return STARTS_WITHOUT_SELECT.test(sql) ? 'Real timings run the statement, so they need a SELECT or WITH statement.' : null;
}

/** Whether `sql` in the editor would take the place of another statement. The editor gives every line break back as \n. */
export function replacesAnother(entered, sql) {
    return entered.trim() !== '' && entered !== sql.replace(/\r\n?/g, '\n');
}

export function create(container) {
    const part = name => container.querySelector(`#sql-studio-${name}`);
    const sourceSelect = part('source');
    const editor = part('editor');
    const replaceHost = part('replace');
    const note = part('note');
    const runButton = part('run');
    const explainButton = part('explain');
    const timingsButton = part('explain-timings');
    const formatButton = part('format');
    const commitBox = part('commit');
    const resultHost = part('result');
    const history = createHistory();
    const historyList = part('history-list');
    const historyPanel = disclosure(part('history'), historyList);

    let api = null;
    let payload = null;
    let sources = null;
    // Kept when its data source goes away: another one must never take its place under a typed statement.
    let selected = null;
    // the bean openStatement() asked for, until the data sources are known
    let requested = null;
    // stands for the link whose query is on its way to the editor, so that a later one wins
    let opening = null;
    // the id of the statement at work, which Cancel names
    let running = null;
    // the timer that ends the wait after a statement
    let settling = null;
    // the rows or the plan in sight, which follow the locale
    let shown = null;
    // whether the reader opened the card, which is built anew for another data source
    let cardOpen = false;
    // what a failed Cancel said, which is over once the statement ended
    let cancelNote = null;

    const tab = selfFetchingTab({
        fetch: () => api.get('/data-sources'),
        renderResult: (panel, answer) => {
            sources = answer.dataSources;
            formatButton.classList.toggle('hidden', !answer.formatter);
            selectRequested();
            selected ??= sources[0]?.name ?? null;
            renderSource();
        },
        renderError: (panel, error) => {
            console.warn('SQL Studio data sources unavailable:', error);
            part('pool').replaceChildren(emptyState(`Pool numbers unavailable: ${failureText(error)}`));
        }
    });

    bindCopyables(container);
    sourceSelect.addEventListener('change', () => {
        selected = sourceSelect.value;
        renderSource();
    });
    editor.addEventListener('input', renderActions);
    // an Enter still held from the button that gave the editor the focus would type over the selection
    let enterBeganHere = false;
    editor.addEventListener('focus', () => { enterBeganHere = false; });
    editor.addEventListener('keydown', event => {
        if (event.key !== 'Enter') return;
        enterBeganHere ||= !event.repeat;
        if (!enterBeganHere) event.preventDefault();
    });
    editor.addEventListener('keydown', event => {
        if (event.key !== 'Enter' || !(event.ctrlKey || event.metaKey)) return;
        event.preventDefault();
        if (!event.repeat) run();
    });
    runButton.addEventListener('click', event => {
        // the second click of a double click, whether the statement still runs or has ended
        if (event.detail > 1) return;
        if (running) cancel();
        else if (!settling) run();
    });
    // a held Enter would press Run again after every answer, or the Cancel or "Keep mine" the focus moved to
    [part('actions'), replaceHost].forEach(buttons => buttons.addEventListener('keydown', event => {
        if (event.key === 'Enter' && event.repeat) event.preventDefault();
    }));
    explainButton.addEventListener('click', () => explain(false));
    timingsButton.addEventListener('click', () => explain(true));
    formatButton.addEventListener('click', format);
    renderHistory();
    renderActions();

    function load(data, context) {
        api ??= createStudioApi(context.client);
        payload = data;
        renderCard();
        shown?.showLocale(context.locale);
        const loaded = tab.load(container, context);
        const {trace, span} = context.urlParams ?? {};
        if (trace === undefined) return loaded;
        // used up, or the next refresh would bring the query back; setUrlParams skips a hash with a detail
        replaceAppHash({tab: id});
        return openFromTrace(trace, span, loaded, context);
    }

    async function openFromTrace(traceId, spanId, loaded, {client, features, locale}) {
        const mine = opening = {};
        endReplaceWarning();
        const before = editor.value;
        const focused = document.activeElement;
        showNote('Loading the query from its trace…');
        const {trace, trouble: missing} = await capturedTrace(client, traceId);
        // the data sources tell which times are certain, and the note whether the trace's is one of them
        await loaded;
        if (opening !== mine) return;
        const captured = trace && await capturedStatement(trace, spanId,
            {maskLiteral: features.maskLiteral, sources, matchNow: () => matchedNow(traceId, spanId)});
        if (opening !== mine) return;
        const trouble = missing ?? (captured ? null : 'This query is no longer in its trace.');
        if (trouble) {
            showNote(trouble);
            return;
        }
        const open = () => openStatement({
            sql: captured.sql,
            dataSource: captured.dataSource,
            note: openingNote(captured, {sources, maskLiteral: features.maskLiteral, locale})
        });
        const focusFollows = [focused, document.body].includes(document.activeElement);
        if (replacesAnother(editor.value, captured.sql)) {
            const keepButton = warnBeforeReplacing(open);
            // whoever typed meanwhile may still be typing, and must not press a button by it
            if (focusFollows && editor.value === before) keepButton.focus();
        } else {
            open();
            if (focusFollows) editor.focus();
        }
    }

    /** The server's match of the span among this run's data sources, or null where it could not answer. */
    async function matchedNow(traceId, spanId) {
        try {
            return await api.get('/data-sources/match', {params: {trace: traceId, span: spanId}}) ?? null;
        } catch (error) {
            console.warn('SQL Studio could not match the data source:', error);
            return null;
        }
    }

    /** Leaves everything as it is until the reader decides. Returns the button that changes nothing. */
    function warnBeforeReplacing(replace) {
        const answer = (text, act, attrs) => {
            const control = button({className: 'pk-btn', text, attrs});
            control.addEventListener('click', event => {
                ignoreRestOfDoubleClick(event);
                act();
                editor.focus();
            });
            return control;
        };
        const keepButton = answer('Keep mine', endReplaceWarning, {'aria-describedby': 'sql-studio-replace-text'});
        showNote('');
        replaceHost.replaceChildren(el('div', {className: 'pk-callout pk-callout--warning pk-sql-replace'},
            el('p', {className: 'pk-sql-replace__text', attrs: {id: 'sql-studio-replace-text'},
                text: 'The query from the trace will replace the statement you entered.'}),
            answer('Replace', replace), keepButton));
        return keepButton;
    }

    /** What stands below the warning moves up under the pointer, where the second click would press it. */
    function ignoreRestOfDoubleClick(click) {
        const types = ['mousedown', 'click'];
        let previous = click;
        const ignore = event => {
            if (belongsToDoubleClick(event, previous)) {
                previous = event;
                event.preventDefault();
                event.stopPropagation();
            } else {
                types.forEach(type => window.removeEventListener(type, ignore, true));
            }
        };
        types.forEach(type => window.addEventListener(type, ignore, true));
    }

    /** Whatever the reader does with the statement in the editor means that they keep it. */
    function endReplaceWarning() {
        replaceHost.replaceChildren();
    }

    // --- Data source ------------------------------------------------------------------

    function source() {
        return sources?.find(({name}) => name === selected);
    }

    function selectRequested() {
        if (sources?.some(({name}) => name === requested)) selected = requested;
        if (sources) requested = null;
    }

    function renderSource() {
        const names = sources?.map(({name}) => name) ?? [];
        const offered = selected == null || names.includes(selected) ? names : [selected, ...names];
        renderIfChanged(sourceSelect, JSON.stringify([offered, names]), () => sourceSelect.replaceChildren(
            ...offered.map(name => el('option',
                {text: names.includes(name) ? name : `${name} (no longer there)`, attrs: {value: name}}))));
        sourceSelect.value = selected;
        part('source-row').classList.toggle('hidden', offered.length < 2);
        renderCard();
        renderPool();
        renderActions();
    }

    function renderCard() {
        if (selected == null) return;
        const read = payload.dataSources?.find(({name}) => name === selected);
        keyedChildren(part('card'), [read ?? {name: selected, unread: true}], {
            key: ({name}) => name,
            build: dataSource => (dataSource.unread
                ? unreadDataSourceCard(dataSource.name)
                : dataSourceCard(dataSource, {collapsible: {expanded: cardOpen, onToggle: open => { cardOpen = open; }}}))
        });
    }

    function renderPool() {
        const pool = source()?.pool;
        part('pool').replaceChildren(...(pool ? poolTiles(pool, tab.context()) : [poolTile('Connection pool', 'Not available')]));
    }

    // --- Statement --------------------------------------------------------------------

    function renderActions() {
        const ready = selected != null && editor.value.trim() !== '';
        const current = source();
        const refusal = current ? explainRefusal(current, editor.value) : null;
        const explainable = ready && !running && current != null && refusal == null;

        runButton.textContent = running ? 'Cancel' : 'Run';
        runButton.disabled = !running && !ready;
        // not disabled, which would take the focus
        if (settling) runButton.setAttribute('aria-disabled', 'true');
        else runButton.removeAttribute('aria-disabled');
        explainButton.disabled = !explainable;
        const unmeasurable = timingsRefusal(editor.value);
        timingsButton.disabled = !explainable || unmeasurable != null;
        timingsButton.classList.toggle('hidden', !current?.timings);
        part('timings-note').classList.toggle('hidden', !current?.timings);
        part('timings-note').textContent = unmeasurable ?? 'Explain with real timings runs the statement.';
        part('explain-note').textContent = refusal ?? '';
        formatButton.disabled = editor.value.trim() === '';
        sourceSelect.disabled = Boolean(running);
        commitBox.disabled = Boolean(running);
    }

    /**
     * Sends one statement and shows its answer or its failure. One at a time: a second one while
     * the first is at work is dropped, and Run is its Cancel until then.
     */
    async function execute(route, statement, {announcement, show, fail}) {
        if (running) return;
        running = newStatementId();
        settle(false);
        const pressed = document.activeElement;
        showNote('');
        renderActions();
        // a disabled button gives up the focus; Cancel is what the reader may want next
        if (pressed.disabled) runButton.focus();
        announce(announcement);
        try {
            show(await api.post(route, {id: running, ...statement}));
        } catch (error) {
            fail(error);
        } finally {
            running = null;
            if (note.textContent === cancelNote) showNote('');
            settle(true);
            renderActions();
            if (document.activeElement === runButton) pressed.focus();
            tab.refetch();
        }
    }

    function settle(on) {
        clearTimeout(settling);
        settling = on ? setTimeout(() => {
            settling = null;
            renderActions();
        }, LATE_CANCEL_MS) : null;
    }

    async function run() {
        if (runButton.disabled || running) return;
        endReplaceWarning();
        const statement = {dataSource: selected, sql: editor.value};
        const commit = commitBox.checked;
        remember(statement.sql);
        showRunning(`Running on ${statement.dataSource}…`);
        await execute('/run', {...statement, commit}, {
            announcement: 'Running',
            show: answer => {
                showAnswer(resultGrid(answer, {...display(statement), onCountAll: () => countAll(statement)}));
            },
            fail: error => showFailure(error, {commit})
        });
        commitBox.checked = false;
    }

    /** Counts the statement the rows came from, whatever the editor holds by now. */
    async function countAll(statement) {
        if (running) return;
        const counted = shown;
        resultHost.querySelector('.pk-sql-failure')?.remove();
        counted.counting(true);
        await execute('/count', statement, {
            announcement: 'Counting',
            show: ({count}) => {
                counted.showTotal(count);
                announce(counted.summary());
            },
            fail: error => {
                counted.counting(false);
                resultHost.prepend(failure(error));
                announce(failureText(error));
            }
        });
    }

    async function explain(timings) {
        if (running) return;
        endReplaceWarning();
        const statement = {dataSource: selected, sql: editor.value};
        const readable = source().explain === 'TREE';
        remember(statement.sql);
        showRunning(`Explaining on ${statement.dataSource}…`);
        await execute('/explain', {...statement, timings}, {
            announcement: 'Explaining',
            show: plan => showAnswer(planView(plan, {...display(statement), readable})),
            fail: error => showFailure(error, timings ? {commit: false} : {})
        });
    }

    async function cancel() {
        const id = running;
        let trouble = null;
        try {
            const {cancelled} = await api.post('/cancel', {id});
            if (!cancelled) trouble = 'The statement could not be cancelled. It may be starting or about to end. Try again.';
        } catch (error) {
            trouble = `Cancel failed: ${failureText(error)}`;
        }
        if (trouble && running === id) {
            cancelNote = trouble;
            showNote(trouble);
        }
    }

    async function format() {
        endReplaceWarning();
        const sql = editor.value;
        const dataSource = selected;
        let message = '';
        try {
            const {sql: formatted} = await api.post('/format', {dataSource, sql});
            // the reader typed on, and that text wins
            if (editor.value !== sql) return;
            if (formatted == null) {
                message = 'This statement cannot be formatted, so it stays as it is.';
            } else {
                fillEditor(formatted);
                announce('The statement is formatted');
            }
        } catch (error) {
            message = `Format failed: ${failureText(error)}`;
        }
        showNote(message);
    }

    // --- Output -----------------------------------------------------------------------

    /** The card and the tiles can leave the result below the window; the editor then moves to the top. */
    function showResult(content) {
        resultHost.replaceChildren(content);
        if (resultHost.getBoundingClientRect().top > window.innerHeight * 0.6) {
            part('editor-head').scrollIntoView();
        }
    }

    /** What a view of an answer to `statement` needs to know beside it. */
    function display(statement) {
        return {locale: tab.context().locale, source: sources.length > 1 ? statement.dataSource : null};
    }

    function showAnswer(view) {
        shown = view;
        showResult(view.element);
        announce(view.summary());
    }

    function showRunning(text) {
        shown = null;
        showResult(loadingBlock(text));
    }

    function showFailure(error, options) {
        showResult(failure(error, options));
        announce(failureText(error, options));
    }

    function showNote(text) {
        note.textContent = text;
    }

    function announce(text) {
        part('status').textContent = text;
    }

    function fillEditor(sql) {
        editor.value = sql;
        renderActions();
    }

    /** Another statement in the editor. The tick was meant for the one before, and one at work has read it already. */
    function replaceStatement(sql, noteText = '') {
        endReplaceWarning();
        commitBox.checked = false;
        fillEditor(sql);
        showNote(noteText);
    }

    // --- History ----------------------------------------------------------------------

    function remember(sql) {
        history.add(sql);
        renderHistory();
    }

    function renderHistory() {
        const statements = history.entries();
        historyList.replaceChildren(...(statements.length === 0
            ? [emptyState('No statements yet')]
            : [el('ul', {className: 'pk-sql-history'}, ...statements.map(sql => el('li', {}, historyEntry(sql))))]));
    }

    function historyEntry(sql) {
        const entry = button({className: 'pk-unbutton pk-sql-history__entry',
            text: sql.trim().replace(/\s+/g, ' ').slice(0, HISTORY_ENTRY_LENGTH)});
        entry.addEventListener('click', () => {
            replaceStatement(sql);
            historyPanel.setExpanded(false);
            editor.focus();
        });
        return entry;
    }

    /**
     * Puts a statement from elsewhere into the editor and runs nothing. `dataSource` is a bean
     * name; one the application does not have leaves the selection alone. `note` is shown under
     * the editor until the next statement.
     */
    function openStatement({sql, dataSource = null, note: text = ''}) {
        requested = dataSource;
        selectRequested();
        replaceStatement(sql, text);
        if (sources) renderSource();
    }

    return {show: load, update: load, hide: tab.stop, openStatement};
}

/** The trace a link names, as `trace`, or as `trouble` why it is not there. */
async function capturedTrace(client, traceId) {
    const gone = {trouble: 'The trace of this query is no longer stored.'};
    if (!isRouteId(traceId)) return gone;
    try {
        // null where a second link to the same trace superseded the request, and with it this link
        return {trace: await client.get(`/api/traces/${traceId}`)};
    } catch (error) {
        return error.status === 404 ? gone : {trouble: `The query could not be loaded: ${failureText(error)}`};
    }
}

function newStatementId() {
    // not randomUUID(), which plain HTTP from another host does not have
    return Array.from(crypto.getRandomValues(new Uint32Array(4)), part => part.toString(16).padStart(8, '0')).join('');
}

function poolTiles({idle, active, waiting, max, autoCommit, level}, {locale}) {
    const number = value => formatNumber(value, {locale});
    return [
        poolTile('Idle', number(idle), {status: badge(LEVEL_LABELS[level] ?? level, idleLevelVariant(level))}),
        poolTile('Active', number(active)),
        poolTile('Waiting', number(waiting)),
        poolTile('Max', number(max)),
        poolTile('Pool auto-commit', autoCommit ? 'On' : 'Off', {
            attrs: {role: 'group', 'aria-label': 'Pool auto-commit', 'aria-describedby': 'sql-studio-commit-note'}
        })
    ];
}

function poolTile(label, value, {status, attrs} = {}) {
    return el('div', {className: 'pk-insight-tile pk-insight-tile--compact', attrs},
        el('div', {className: 'pk-insight-tile__text'},
            el('div', {className: 'pk-insight-tile__label pk-label', text: label}),
            el('div', {className: 'pk-insight-tile__value', text: value})),
        status);
}

/**
 * The browser counts by the system's own time for a double click, but Firefox and WebKit take each tap for a first
 * click. A detail of 0 is a key.
 */
function belongsToDoubleClick(event, previous) {
    const near = Math.hypot(event.clientX - previous.clientX, event.clientY - previous.clientY) < DOUBLE_TAP_PX;
    return event.detail > 1 || (event.detail === 1 && near && event.timeStamp - previous.timeStamp < DOUBLE_TAP_MS);
}

/** The detail in full with its line breaks, and the database's own codes where it gave some. */
function failure(error, options) {
    const {sqlState, vendorCode, cancelled} = error.problem ?? {};
    const codes = [sqlState && `SQLSTATE ${sqlState}`, vendorCode != null && `vendor code ${vendorCode}`].filter(Boolean);
    return el('div', {className: `pk-callout pk-callout--${cancelled ? 'warning' : 'danger'} pk-sql-failure`},
        el('p', {className: 'pk-sql-failure__detail', text: failureText(error, options)}),
        codes.length > 0 ? el('p', {className: 'pk-sql-failure__codes', text: codes.join(', ')}) : null);
}
