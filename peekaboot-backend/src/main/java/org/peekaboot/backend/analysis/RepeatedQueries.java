package org.peekaboot.backend.analysis;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.peekaboot.backend.domain.api.IssueSeverity;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.IssueUnit;
import org.peekaboot.backend.domain.trace.RepeatedQueryIssue;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.tracing.tags.MaskedQueryTextTag;

/** Finds the N+1 shape, one span running the same statement again and again where one query would do. */
final class RepeatedQueries {

    private RepeatedQueries() {}

    /**
     * Queries count whether they sit beside their connection span or under it, and the span that ran them owns the
     * issue. They are listed by start, so where the tree hangs them does not change the order.
     */
    static List<RepeatedQueryIssue> under(SpanNode parent, int threshold) {
        Map<String, List<SpanNode>> byStatement = parent.children().stream()
                .flatMap(child -> DbSpans.isConnection(child) ? child.children().stream() : Stream.of(child))
                .filter(RepeatedQueries::hasAComparableStatement)
                .sorted(Comparator.comparing(SpanNode::startTime, Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.groupingBy(
                        child -> SqlNormalizer.normalize(child.statement().text()),
                        LinkedHashMap::new,
                        Collectors.toList()));
        return byStatement.entrySet().stream()
                .filter(entry -> entry.getValue().size() >= threshold)
                .map(entry -> issue(parent, entry.getKey(), entry.getValue(), threshold))
                .toList();
    }

    /** Text masked from some point to the end matches any statement that starts the same way. */
    private static boolean hasAComparableStatement(SpanNode query) {
        Map<String, String> tags = query.tags();
        return query.statement() != null && !MaskedQueryTextTag.isMaskedToTheEnd(tags);
    }

    private static RepeatedQueryIssue issue(SpanNode parent, String statement, List<SpanNode> queries, int threshold) {
        int count = queries.size();
        long totalMs = queries.stream().mapToLong(SpanNode::durationMs).sum();
        return new RepeatedQueryIssue(
                IssueType.REPEATED_QUERY,
                IssueSeverity.WARNING,
                parent.spanId(),
                count,
                threshold,
                IssueUnit.QUERIES,
                "This span ran the same statement " + count + " times, " + totalMs + " ms in total.",
                statement,
                count,
                totalMs,
                queries.stream().map(SpanNode::spanId).toList());
    }
}
