package org.peekaboot.backend.mapper.trace;

import java.util.List;
import java.util.Map;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.domain.trace.QueryInfo;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceData;

public class QueryExtractor {

    /** {@code queries} comes from {@link TraceTreeMapper#served} for the same {@code traceData}. */
    public List<QueryInfo> extract(TraceData traceData, TraceQueries queries) {
        return extract(traceData.spans(), queries);
    }

    /** The queries among {@code spans}, which are some or all of the spans {@code queries} was built from. */
    List<QueryInfo> extract(List<SpanData> spans, TraceQueries queries) {
        return spans.stream()
                .filter(DbSpans::isDatabaseCall)
                .map(span -> extractQuery(span, queries))
                .toList();
    }

    private QueryInfo extractQuery(SpanData span, TraceQueries queries) {
        Map<String, String> tags = span.tags();
        String dbSystem = DbSpans.system(tags);
        String dataSourceName = DbSpans.dataSourceName(tags);

        return new QueryInfo(
                span.spanId(),
                dbSystem,
                dataSourceName,
                span.durationMs(),
                queries.rowCount(span.spanId()),
                queries.statement(span));
    }
}
