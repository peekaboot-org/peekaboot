/**
 * Trace-detail overlay - Queries tab: the list of captured database queries. Each entry
 * carries its span's id (the backend's QueryInfo.spanId) as a stable anchor, so the
 * Spans tab's query link can land on it - and links back to that span in the span tree
 * via view.goToSpan (see trace-detail.js's jumpToElement). Its statement is the query's own
 * `statement`, the same one its span carries. A query without one shows its span's command.
 */
import {isDataStoreCall} from '../../shared/call-types.js';
import {emptyState} from '../../shared/components.js';
import {el} from '../../shared/dom.js';
import {querySeverity, severityClass} from '../../shared/severity.js';
import {formatCount, formatDurationMs} from '../../shared/format.js';
import {slowBadge} from '../../shared/trace-stats.js';
import {spanTreeLink} from '../span-tree-link.js';
import {statementView} from '../statement-view.js';
import {traceSpans} from '../../shared/trace-spans.js';

export function render(container, trace, view = {}) {
    const queries = trace.data.queries || [];

    if (queries.length === 0) {
        container.replaceChildren(emptyState('No database queries recorded'));
        return;
    }

    const spans = new Map(Array.from(traceSpans(trace), span => [span.spanId, span]));
    container.replaceChildren(...queries.map((query, index) => queryItem(query, index, spans.get(query.spanId), view)));
}

function queryItem(query, index, span, view) {
    const duration = query.durationMs || 0;
    const durationClass = isDataStoreCall(span) ? null : querySeverity(duration, view.features);
    const spanId = query.spanId || '';

    const meta = el('span', {className: 'pk-query-meta'},
        el('span', {
            className: 'pk-query__duration' + (durationClass ? ` ${severityClass(durationClass)}` : ''),
            text: formatDurationMs(duration, {locale: view.locale})
        }),
        durationClass ? slowBadge() : null);
    if (query.rowCount != null) {
        meta.append(el('span', {
            className: 'pk-query-rows',
            text: formatCount(Number(query.rowCount), 'row', {locale: view.locale})
        }));
    }
    if (spanId && view.goToSpan) {
        meta.append(spanTreeLink(spanId, view.goToSpan, "Show this query's span in the span tree"));
    }

    return el('div', {className: 'pk-query-item', attrs: {'data-span-id': spanId || null}},
        el('div', {className: 'pk-query-header'},
            el('span', {className: 'pk-query-system', text: `${index + 1}. ${queryLabel(query)}`}),
            meta),
        query.statement
            ? statementView(query.statement, span, {locale: view.locale, action: spanId ? view.sqlStudioLink?.(spanId) : null})
            : el('div', {className: 'pk-code-block', text: command(span) || 'Unknown query'}));
}

/** What the span ran, such as Redis's GET, under the OpenTelemetry name or the one it replaced; Lettuce still uses the old one. */
function command(span) {
    return span?.tags['db.operation.name'] || span?.tags['db.operation'];
}

/** A query named by its DataSource alone already shows that name as its system, so it is not repeated. */
function queryLabel(query) {
    const system = (query.dbSystem || 'SQL').toUpperCase();
    const name = query.dataSourceName;
    return name && name.toUpperCase() !== system ? `${system} · ${name}` : system;
}
