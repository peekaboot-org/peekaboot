/**
 * Trace-detail overlay - the link from a query, in the Queries tab and in its span's panel alike,
 * to the SQL Studio tab. It names the trace and the span and never the statement: the tab reads
 * that from the application's own trace.
 */
import {el} from '../shared/dom.js';
import {buildAppHash} from '../shared/url-state.js';

/** `dashboardUrl` is where the dashboard is, from an application page, and null within the dashboard itself. */
export function sqlStudioLink(traceId, spanId, dashboardUrl) {
    const attrs = {href: `${dashboardUrl ?? ''}${buildAppHash({tab: 'sql-studio', params: {trace: traceId, span: spanId}})}`};
    if (dashboardUrl !== null) Object.assign(attrs, {target: '_blank', rel: 'noopener', title: 'Opens in a new tab'});
    return el('a', {className: 'pk-btn pk-btn--small', text: 'Open in SQL Studio', attrs});
}
