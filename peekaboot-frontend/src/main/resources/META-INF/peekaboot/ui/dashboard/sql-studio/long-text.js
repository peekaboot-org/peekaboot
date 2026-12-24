/** A text too long for its place in a table, opened on request. */
import {button, el} from '../../shared/dom.js';

const PREVIEW_LENGTH = 200;

/** `text` as child nodes. `end` follows the whole text, so not before a long one is open. */
export function longText(text, end = null) {
    if (text.length <= PREVIEW_LENGTH) return [text, end];

    const preview = `${text.slice(0, PREVIEW_LENGTH)}…`;
    const shown = el('span', {text: preview});
    const toggle = button({className: 'pk-unbutton pk-sql-long-text__toggle', text: 'Show all', attrs: {'aria-expanded': 'false'}});
    toggle.addEventListener('click', () => {
        const expand = toggle.getAttribute('aria-expanded') !== 'true';
        toggle.setAttribute('aria-expanded', String(expand));
        shown.replaceChildren(expand ? text : preview, ...(expand && end ? [end] : []));
    });
    return [shown, ' ', toggle];
}
