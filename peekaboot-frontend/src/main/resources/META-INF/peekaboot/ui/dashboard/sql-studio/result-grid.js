/**
 * What a statement answered: a summary line, and below it the rows in pages of 50. The browser
 * holds every fetched row, so a page step asks nobody.
 */
import {badge, cell, pager} from '../../shared/components.js';
import {copyableText} from '../../shared/copyable.js';
import {button, el} from '../../shared/dom.js';
import {formatBytes, formatCount, formatDurationMs, formatNumber} from '../../shared/format.js';
import {resultCsv} from './result-csv.js';

const PAGE_SIZE = 50;
/** A longer text opens on request: a page of 10,000-character cells is nothing to read through. */
const PREVIEW_LENGTH = 200;

const OUTCOME_BADGES = Object.freeze({
    ROLLED_BACK: ['Rolled back', 'strong'],
    NOT_ROLLED_BACK: ['Not rolled back', 'warn'],
    COMMITTED: ['Committed', 'info']
});

const CHANGE_LOST = 'Your changes were not kept. Tick "Commit changes" and run it again to keep them.';
const CHANGE_STAYED = 'The statement changed a table that does not take part in transactions, such as a MyISAM table.'
    + ' That change stayed.';

/**
 * `result` is the answer of a run. `source` names the data source where there are several to tell
 * apart, and `onCountAll` runs when the reader asks how many rows there are beyond the fetched ones.
 *
 * Returns the `element`; `summary()`, what to announce; `showLocale(locale)`, which writes
 * the figures in another locale; and `counting(on)` and `showTotal(count)` for what `onCountAll` starts.
 */
export function resultGrid(result, {locale, source, onCountAll} = {}) {
    const {columns, rows, warnings} = result;
    const hasColumns = columns.length > 0;
    const copies = hasColumns && rows.length > 0;
    let page = 0;
    let total = null;

    const count = el('span', {className: 'pk-sql-summary__count'});
    const facts = el('span', {className: 'pk-sql-summary__facts'});
    const outcome = OUTCOME_BADGES[result.outcome];
    const stayed = result.outcome === 'NOT_ROLLED_BACK';
    const consequence = stayed ? CHANGE_STAYED : lostChange(result);
    const countAll = button({className: 'pk-btn pk-btn--small', text: 'Count all'});
    countAll.addEventListener('click', () => onCountAll?.());
    const copyHost = el('span');

    const body = el('tbody');
    const pages = pager(delta => {
        page += delta;
        showPage();
    });

    const element = el('div', {},
        el('div', {className: 'pk-sql-summary'},
            count,
            outcome ? badge(...outcome) : null,
            facts,
            hasColumns && result.moreRows ? countAll : null,
            copies ? copyHost : null,
            // the copy marks each only with a …
            copies && rows.some(row => row.some(value => value?.cut))
                ? el('span', {className: 'pk-note', text: 'Long texts are cut in the copy too.'})
                : null),
        consequence
            ? el('p', {className: `pk-sql-consequence${stayed ? ' pk-sql-consequence--warning' : ''}`, text: consequence})
            : null,
        warnings.length > 0
            ? el('ul', {className: 'pk-sql-warnings', attrs: {'aria-label': 'Warnings of the database'}},
                ...warnings.map(warning => el('li', {text: warning})))
            : null,
        hasColumns ? grid(columns, body) : null,
        hasColumns && rows.length > PAGE_SIZE ? pages.element : null);

    function countText() {
        if (result.updateCount != null) {
            return result.updateCount >= 0 ? `${formatCount(result.updateCount, 'row', {locale})} changed` : 'Done';
        }
        if (!result.moreRows) return formatCount(rows.length, 'row', {locale});
        const shown = formatNumber(rows.length, {locale});
        return `${total == null ? `${shown}+` : formatNumber(total, {locale})} rows, showing the first ${shown}`
            + (result.cutBySize ? ' because of their size' : '');
    }

    function factsText() {
        return [formatDurationMs(result.durationMs, {locale}), source].filter(Boolean).join(' on ');
    }

    function showFigures() {
        count.textContent = countText();
        facts.textContent = factsText();
        copyHost.replaceChildren(copyableText(() => resultCsv(columns, rows),
            {label: `${formatCount(rows.length, 'row', {locale})} as CSV`}));
        pages.show(page, Math.ceil(rows.length / PAGE_SIZE), locale);
    }

    function showPage() {
        const start = page * PAGE_SIZE;
        body.replaceChildren(...rows.slice(start, start + PAGE_SIZE)
            .map(row => el('tr', {}, ...row.map(value => cell({}, cellContent(value, locale))))));
        pages.show(page, Math.ceil(rows.length / PAGE_SIZE), locale);
    }

    showFigures();
    showPage();

    return {
        element,
        summary: () => [[countText(), outcome?.[0], factsText()].filter(Boolean).join(', '), consequence]
            .filter(Boolean).join('. '),
        showLocale(next) {
            if (next === locale) return;
            locale = next;
            showFigures();
        },
        counting(on) {
            countAll.textContent = on ? 'Counting…' : 'Count all';
        },
        showTotal(rowCount) {
            total = rowCount;
            count.textContent = countText();
            const hadFocus = document.activeElement === countAll;
            countAll.remove();
            if (hadFocus) copyHost.firstElementChild.focus();
        }
    };
}

/** What to say of a change that was rolled back, or null. A change can also answer with the rows it changed. */
function lostChange({outcome, updateCount, rows}) {
    const changed = updateCount == null ? rows.length > 0 : updateCount !== 0;
    return outcome === 'ROLLED_BACK' && changed ? CHANGE_LOST : null;
}

/** The scroll box takes focus, or its far columns would be out of a keyboard's reach. */
function grid(columns, body) {
    const head = el('tr', {}, ...columns.map(({name, type}) => el('th', {attrs: {scope: 'col'}},
        el('span', {className: 'pk-sql-column__name', text: name}), ' ',
        el('span', {className: 'pk-sql-column__type', text: type}))));
    return el('div', {className: 'pk-table-scroll', attrs: {tabindex: '0', role: 'region', 'aria-label': 'Result rows'}},
        el('table', {className: 'pk-table pk-table--card pk-sql-grid'}, el('thead', {}, head), body));
}

/** NULL and the empty text are placeholders in the .pk-note style, so neither is mistaken for a value. */
function cellContent(value, locale) {
    if (value == null) return el('span', {className: 'pk-note', text: 'NULL'});
    if (value.binaryBytes != null) {
        return el('span', {className: 'pk-note', text: `binary, ${formatBytes(value.binaryBytes, {locale})}`});
    }
    if (value.text === '') return el('span', {className: 'pk-note', text: 'empty'});
    return el('div', {className: 'pk-sql-cell'}, ...textContent(value, locale));
}

function textContent({text, cut}, locale) {
    const cutNote = cut
        ? el('span', {className: 'pk-note', text: ` cut after ${formatNumber(text.length, {locale})} characters`})
        : null;
    if (text.length <= PREVIEW_LENGTH) return [text, cutNote];

    const shown = el('span', {text: `${text.slice(0, PREVIEW_LENGTH)}…`});
    const toggle = button({className: 'pk-unbutton pk-sql-cell__toggle', text: 'Show all', attrs: {'aria-expanded': 'false'}});
    toggle.addEventListener('click', () => {
        const expand = toggle.getAttribute('aria-expanded') !== 'true';
        toggle.setAttribute('aria-expanded', String(expand));
        shown.replaceChildren(expand ? text : `${text.slice(0, PREVIEW_LENGTH)}…`, ...(expand && cutNote ? [cutNote] : []));
    });
    return [shown, ' ', toggle];
}
