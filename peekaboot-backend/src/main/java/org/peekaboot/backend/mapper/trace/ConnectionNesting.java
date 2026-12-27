package org.peekaboot.backend.mapper.trace;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.tracing.event.SpanData;

/**
 * Where the served tree hangs a JDBC span the instrumentation recorded beside its connection: under that
 * connection. datasource-micrometer before 1.5.2 and 2.3.2 parents statements, result sets and generated keys to
 * the span that took the connection (https://github.com/jdbc-observations/datasource-micrometer/issues/132).
 * Only the tree moves them; every reader of the stored spans keeps the recorded parent.
 */
final class ConnectionNesting {

    private ConnectionNesting() {}

    /**
     * {@code spans} with each JDBC span that is no connection re-parented to the one connection beside it whose
     * window holds its start and whose pool matches, where both name one. A span with no such connection, or with
     * more than one, keeps its parent, and so does one already under a connection. {@code root} keeps its place, since
     * the tree hangs from it. The spans themselves are copied, never changed.
     */
    static List<SpanData> regrouped(List<SpanData> spans, @Nullable SpanData root) {
        Map<String, List<SpanData>> connectionsByParentId = spans.stream()
                .filter(span -> span.parentId() != null && DbSpans.isConnection(span))
                .collect(Collectors.groupingBy(SpanData::parentId));
        if (connectionsByParentId.isEmpty()) {
            return spans;
        }
        Set<String> connectionIds = connectionsByParentId.values().stream()
                .flatMap(List::stream)
                .map(SpanData::spanId)
                .collect(Collectors.toSet());
        String rootId = root == null ? null : root.spanId();
        return spans.stream()
                .map(span -> {
                    String connectionId = span.spanId().equals(rootId)
                            ? null
                            : connectionOf(span, connectionsByParentId, connectionIds);
                    return connectionId == null ? span : span.withParentId(connectionId);
                })
                .toList();
    }

    private static @Nullable String connectionOf(
            SpanData span, Map<String, List<SpanData>> connectionsByParentId, Set<String> connectionIds) {
        String parentId = span.parentId();
        if (parentId == null || connectionIds.contains(parentId) || !isStatementLike(span)) {
            return null;
        }
        List<SpanData> holding = connectionsByParentId.getOrDefault(parentId, List.of()).stream()
                .filter(connection -> holds(connection, span))
                .toList();
        return holding.size() == 1 ? holding.getFirst().spanId() : null;
    }

    /**
     * A JDBC span or a SQL query that ran on a connection rather than being one, with a start to place it by. The
     * default mode tags no {@code jdbc.*} on a statement without Hikari, so the query test keeps it with its result set.
     */
    private static boolean isStatementLike(SpanData span) {
        return span.startTime() != null
                && (DbSpans.isJdbcSpan(span) || DbSpans.isSqlQuery(span))
                && !DbSpans.isConnection(span);
    }

    /** Both ends count, so a span that starts on the exact instant its connection starts or ends still ran on it. */
    private static boolean holds(SpanData connection, SpanData span) {
        Instant start = connection.startTime();
        Instant end = connection.endTime();
        Instant at = span.startTime();
        if (start == null || end == null || at == null) {
            return false;
        }
        return !at.isBefore(start) && !at.isAfter(end) && samePool(connection, span);
    }

    /** A span that names no pool could have run on any connection, so only the window decides. */
    private static boolean samePool(SpanData connection, SpanData span) {
        String connectionPool = DbSpans.poolOf(connection.tags());
        String spanPool = DbSpans.poolOf(span.tags());
        return connectionPool == null || spanPool == null || connectionPool.equals(spanPool);
    }
}
