/**
 * Trace-detail overlay - a query's statement, in the Queries tab and in its span's panel alike.
 */
import {el} from '../shared/dom.js';
import {sqlView} from '../shared/sql-view.js';

/** `tags` are the span's own; `options` are sqlView's. A Redis statement is no SQL, so it is shown without sqlView's controls. */
export function statementView(statement, tags, options) {
    return isRedis(tags) ? el('div', {className: 'pk-code-block', text: statement.text}) : sqlView(statement, options);
}

function isRedis(tags) {
    return (tags?.['db.system.name'] || tags?.['db.system']) === 'redis';
}
