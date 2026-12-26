/**
 * Trace-detail overlay - a query's statement, in the Queries tab and in its span's panel alike.
 */
import {el} from '../shared/dom.js';
import {isDataStoreCall} from '../shared/call-types.js';
import {sqlView} from '../shared/sql-view.js';

/** `span` is the statement's own, where the trace still has it; `options` are sqlView's. A data store's statement is no SQL, so it is shown without sqlView's controls. */
export function statementView(statement, span, options) {
    return isDataStoreCall(span)
        ? el('div', {className: 'pk-code-block', text: statement.text})
        : sqlView(statement, options);
}
