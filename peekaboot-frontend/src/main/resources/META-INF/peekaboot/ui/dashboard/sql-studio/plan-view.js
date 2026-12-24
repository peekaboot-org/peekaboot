/**
 * How the database would run a statement, or ran it: the findings, then the plan's steps as an
 * indented table. The server reads and judges the plan; an engine it cannot read shows its text alone.
 */
import {badge, disclosure} from '../../shared/components.js';
import {copyableText} from '../../shared/copyable.js';
import {button, el} from '../../shared/dom.js';
import {formatCount, formatNumber} from '../../shared/format.js';
import {jumpTo} from '../../shared/jump.js';
import {findingSeverityVariant} from '../../shared/severity.js';
import {longText} from './long-text.js';

const FINDING_LABELS = Object.freeze({
    DISCARDING_SCAN: 'Scan discards most rows',
    LARGE_SCAN: 'Scan of a large table',
    REPEATED_SCAN: 'Repeated full scan',
    UNCONDITIONED_JOIN: 'Join without a condition',
    SPILL: 'Spilled to disk',
    TEMPORARY_TABLE: 'Temporary table',
    ESTIMATE_OFF: 'Row estimate far off',
    SLOWEST_STEP: 'Slowest step'
});

export const FINDING_TYPES = Object.keys(FINDING_LABELS);

const SEVERITY_LABELS = Object.freeze({WARNING: 'Warning', NOTE: 'Note'});

const ESTIMATE_COLUMNS = [
    {label: 'Estimated rows', text: ({estimatedRows}, locale) => rowsText(estimatedRows, locale)},
    {label: 'Cost', text: ({cost}, locale) => decimalsText(cost, locale)}
];
const TIMING_COLUMNS = [
    ESTIMATE_COLUMNS[0],
    {label: 'Actual rows', text: ({actualRows}, locale) => rowsText(actualRows, locale)},
    {label: 'Loops', text: ({loops}, locale) => rowsText(loops, locale)},
    {label: 'Time (ms)', text: ({timeMs}, locale) => decimalsText(timeMs, locale)},
    {label: 'Own time (ms)', text: ({ownTimeMs}, locale) => decimalsText(ownTimeMs, locale)},
    ESTIMATE_COLUMNS[1]
];

const ESTIMATE_LEGEND = 'Rows and cost are the database’s estimates for one loop of a step,'
    + ' and for one process where several work in parallel. Cost includes the steps below.';
const TIMING_LEGEND = 'Rows add up all loops of a step, and each parallel process counts as a loop.'
    + ' Time is the elapsed time of all loops, so processes that work side by side count once.'
    + ' It includes the steps below, own time does not.'
    + ' Cost is the database’s estimate for one loop, the steps below included.';
const NOT_RUN_LEGEND = ' A step that did not run here has its estimate for one loop.';

const UNREAD = 'Peekaboot cannot read the steps of this plan, so here it is as the database wrote it.';

/**
 * `plan` is the answer to an explain. `source` names the data source where there are several to
 * tell apart, and `readable` says that plans of this database can be read, so one without steps
 * needs a reason.
 *
 * Returns the `element`; `summary()`, what to announce; and `showLocale(locale)`, which writes the
 * figures in another locale.
 */
export function planView(plan, {locale, source, readable} = {}) {
    const {root, raw, findings, timings} = plan;
    const facts = el('span', {className: 'pk-sql-summary__facts', text: factsText(plan, source)});
    const copy = copyableText(() => raw, {label: 'raw plan'});
    if (root == null) {
        return {
            element: el('div', {},
                el('div', {className: 'pk-sql-summary'}, facts, copy),
                readable ? el('p', {className: 'pk-note pk-sql-unread-plan', text: UNREAD}) : null,
                rawPlan(raw)),
            summary: () => (readable ? `The plan is ready. ${UNREAD}` : 'The plan is ready'),
            showLocale() {}
        };
    }

    const count = findingCount(findings);
    const rawToggle = button({className: 'pk-btn pk-btn--small pk-btn--expand', text: 'Raw plan'});
    const rawText = rawPlan(raw);
    disclosure(rawToggle, rawText);
    const tree = stepTable(root, findings, timings);
    tree.showLocale(locale);

    return {
        element: el('div', {},
            el('div', {className: 'pk-sql-summary'},
                el('span', {className: 'pk-sql-summary__count', text: count}),
                facts,
                rawToggle,
                copy),
            rawText,
            findings.length > 0 ? findingList(findings, tree.steps) : null,
            tree.element,
            el('p', {className: 'pk-note pk-plan-legend', text: legend(root, timings)})),
        summary: () => `The plan is ready. ${count}`,
        showLocale: tree.showLocale
    };
}

/** The text of a plan without steps may hold no estimates. */
function factsText({root, timings}, source) {
    if (timings) return ['With real timings', source].filter(Boolean).join(' on ');
    return root == null
        ? ['Not run', source].filter(Boolean).join(', on ')
        : ['Estimates only', source].filter(Boolean).join(' on ');
}

/** Every step of the tree under `root` with its depth, each before the steps it reads from. */
export function planSteps(root, depth = 0) {
    return [{node: root, depth}, ...root.children.flatMap(child => planSteps(child, depth + 1))];
}

/** A number of rows or loops, which an average or an estimate can leave with a fraction. */
export function rowsText(value, locale) {
    if (value == null) return '-';
    if (value > 0 && value < 0.5) return '<1';
    return formatNumber(value, {locale, decimals: 0});
}

/** A time or a cost, down to the hundredth. */
export function decimalsText(value, locale) {
    if (value == null) return '-';
    if (value > 0 && value < 0.005) return `<${formatNumber(0.01, {locale})}`;
    return formatNumber(value, {locale, decimals: 2});
}

/** What the figures of the plan under `root` cover. */
function legend(root, timings) {
    if (!timings) return ESTIMATE_LEGEND;
    return planSteps(root).some(({node}) => didNotRun(node)) ? TIMING_LEGEND + NOT_RUN_LEGEND : TIMING_LEGEND;
}

/**
 * `loops` is null, and never 0, where the statement was not run. MySQL also leaves the loops out
 * where the step ran elsewhere in the plan or while it was planned.
 */
function didNotRun({loops}) {
    return loops === 0;
}

function findingCount(findings) {
    const warnings = findings.filter(({severity}) => severity === 'WARNING').length;
    const notes = findings.length - warnings;
    return [warnings && formatCount(warnings, 'warning'), notes && formatCount(notes, 'note')]
        .filter(Boolean).join(', ') || 'No findings';
}

function findingId(index) {
    return `sql-studio-finding-${index}`;
}

/** The findings in the server's order. `steps` holds each step's number and row by the step's id. */
function findingList(findings, steps) {
    return el('ul', {className: 'pk-plan-findings', attrs: {'aria-label': 'Findings'}},
        ...findings.map(({type, severity, nodeId, text}, index) => {
            const {node, number, row} = steps.get(nodeId);
            const jump = button({className: 'pk-unbutton pk-plan-findings__step', title: 'Show this step in the plan',
                text: [`Step ${number}:`, node.operation, node.target].filter(Boolean).join(' ')});
            jump.addEventListener('click', () => jumpTo(row));
            return el('li', {attrs: {id: findingId(index)}},
                badge(SEVERITY_LABELS[severity], findingSeverityVariant(severity)),
                el('div', {},
                    el('div', {className: 'pk-plan-findings__head'},
                        el('strong', {text: FINDING_LABELS[type]}), ' ', jump),
                    el('p', {className: 'pk-plan-findings__text', text})));
        }));
}

/**
 * One row per step, numbered so that a finding can name it. The depth reaches the stylesheet
 * through the CSSOM, which a page's strict CSP lets through.
 */
function stepTable(root, findings, timings) {
    const columns = timings ? TIMING_COLUMNS : ESTIMATE_COLUMNS;
    const entries = planSteps(root).map(({node, depth}, index) => {
        const number = index + 1;
        const figures = columns.map(({label}) =>
            el('div', {className: 'pk-table__num pk-plan__figure', attrs: {role: 'cell', 'data-label': label}}));
        return {node, number, depth, figures, row: stepRow(node, number, depth, figures, findings)};
    });
    const element = el('div', {className: `pk-plan${timings ? ' pk-plan--timings' : ''}`, attrs: {role: 'table', 'aria-label': 'Query plan'}},
        el('div', {className: 'pk-plan__head', attrs: {role: 'row'}},
            ...['Step', ...columns.map(({label}) => label)].map(label =>
                el('div', {className: 'pk-label', text: label, attrs: {role: 'columnheader'}}))),
        ...entries.map(({row}) => row));
    element.style.setProperty('--pk-plan-deepest', Math.max(1, ...entries.map(({depth}) => depth)));

    return {
        element,
        steps: new Map(entries.map(entry => [entry.node.id, entry])),
        showLocale(locale) {
            entries.forEach(({node, figures}) => figures.forEach((figure, index) => {
                figure.textContent = columns[index].text(node, locale);
            }));
        }
    };
}

function stepRow(node, number, depth, figures, findings) {
    const {id, operation, target, condition} = node;
    const own = findings.map((finding, index) => ({...finding, index})).filter(({nodeId}) => nodeId === id);
    const row = el('div', {
        className: `pk-plan__step${own.some(({severity}) => severity === 'WARNING') ? ' pk-plan__step--warning' : ''}`,
        attrs: {role: 'row', 'data-step': id, 'aria-describedby': own.map(({index}) => findingId(index)).join(' ') || null}
    },
    el('div', {className: 'pk-plan__name', attrs: {role: 'rowheader'}},
        el('span', {className: 'pk-sr-only', text: `Level ${depth + 1}, step `}),
        el('div', {className: 'pk-plan__guides'}),
        el('div', {className: 'pk-plan__what'},
            el('div', {className: 'pk-plan__line'},
                el('span', {className: 'pk-plan__number', text: `${number}.`}), ' ',
                el('span', {className: 'pk-plan__operation', text: operation}), ' ',
                target ? el('span', {className: 'pk-plan__target', text: target}) : null,
                didNotRun(node) ? badge('Did not run here', 'muted') : null,
                ...own.map(({type, severity, text}) => badge(FINDING_LABELS[type], findingSeverityVariant(severity), {title: text}))),
            condition ? el('div', {className: 'pk-plan__condition'}, ...longText(condition)) : null)),
    ...figures);
    row.style.setProperty('--pk-plan-depth', depth);
    return row;
}

function rawPlan(raw) {
    return el('pre', {className: 'pk-sql-raw-plan', text: raw,
        attrs: {tabindex: '0', role: 'region', 'aria-label': 'Raw query plan'}});
}
