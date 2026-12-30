package org.peekaboot.backend.mapper.trace;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.tracing.event.SpanData;

/** The statements and store commands a trace, or one subtree of it, ran. */
final class QueryCounting {

    private int count;
    private long totalDurationMs;
    private final Map<String, Integer> commandCounts = new LinkedHashMap<>();

    private QueryCounting() {}

    static TraceSummary.QueryCounts of(List<SpanData> spans) {
        QueryCounting totals = new QueryCounting();
        for (SpanData span : spans) {
            if (DbSpans.isSqlQuery(span)) {
                totals.addQuery(span.durationMs());
            } else if (DbSpans.isStoreCommand(span)) {
                totals.addCommand(DbSpans.systemTag(span.tags()));
            }
        }
        return totals.counts();
    }

    static TraceSummary.QueryCounts ofSubtree(SpanNode root) {
        QueryCounting totals = new QueryCounting();
        totals.accumulate(root);
        return totals.counts();
    }

    private void accumulate(SpanNode node) {
        if (DbSpans.isSqlQuery(node)) {
            addQuery(node.durationMs());
        } else if (DbSpans.isStoreCommand(node)) {
            addCommand(DbSpans.systemTag(node.tags()));
        }
        for (SpanNode child : node.children()) {
            accumulate(child);
        }
    }

    private void addQuery(long durationMs) {
        count++;
        totalDurationMs += durationMs;
    }

    private void addCommand(@Nullable String systemTag) {
        commandCounts.merge(SystemNames.displayNameOrNull(systemTag), 1, Integer::sum);
    }

    private TraceSummary.QueryCounts counts() {
        return new TraceSummary.QueryCounts(count, commandCounts, totalDurationMs);
    }
}
