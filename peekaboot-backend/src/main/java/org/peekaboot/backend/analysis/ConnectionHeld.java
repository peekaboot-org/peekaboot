package org.peekaboot.backend.analysis;

import io.micrometer.tracing.Span;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.api.IssueSeverity;
import org.peekaboot.backend.domain.trace.ConnectionHeldIssue;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.IssueUnit;
import org.peekaboot.backend.domain.trace.SpanEvent;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.TraceTree;

/**
 * Finds a JDBC connection held while nothing used it, the shape of a call to another service made inside a
 * transaction. The longest single unused stretch counts, never the sum: many short gaps are ordinary work.
 */
final class ConnectionHeld {

    private static final String ACQUIRED = "acquired";

    private ConnectionHeld() {}

    /** The issues by connection span id. Empty for a truncated trace, where an evicted span could have used the connection. */
    static Map<String, List<ConnectionHeldIssue>> in(TraceTree trace, Duration threshold) {
        Map<String, List<ConnectionHeldIssue>> issues = new LinkedHashMap<>();
        if (trace.truncated()) {
            return issues;
        }
        List<SpanNode> spans = Stream.concat(Stream.ofNullable(trace.rootSpan()), trace.orphans().stream())
                .flatMap(ConnectionHeld::withDescendants)
                .toList();
        PoolUses uses = PoolUses.in(spans);
        List<SpanNode> calls = spans.stream()
                .filter(ConnectionHeld::isCall)
                .sorted(Comparator.comparing(SpanNode::startTime))
                .toList();
        for (SpanNode connection : spans) {
            if (DbSpans.isConnection(connection)) {
                ConnectionHeldIssue issue = issueFor(connection, uses.of(connection), calls, threshold.toMillis());
                if (issue != null) {
                    issues.put(connection.spanId(), List.of(issue));
                }
            }
        }
        return issues;
    }

    private static @Nullable ConnectionHeldIssue issueFor(
            SpanNode connection, List<long[]> uses, List<SpanNode> calls, long thresholdMs) {
        if (connection.startTime() == null) {
            return null;
        }
        long acquiredAt = connection.events().stream()
                .filter(event -> ACQUIRED.equals(event.name()))
                .map(SpanEvent::timestamp)
                .mapToLong(Instant::toEpochMilli)
                .min()
                .orElse(Long.MAX_VALUE);
        long end = endOf(connection);
        if (acquiredAt >= end) {
            return null;
        }
        Stretch stretch = Stretch.longestGap(uses, acquiredAt, end);
        if (stretch.lengthMs() < thresholdMs) {
            return null;
        }
        List<SpanNode> during =
                calls.stream().filter(call -> overlapMs(call, stretch) > 0).toList();
        SpanNode named = null;
        for (SpanNode call : during) {
            if (named == null || overlapMs(call, stretch) > overlapMs(named, stretch)) {
                named = call;
            }
        }
        String dataSource = DbSpans.dataSourceName(connection.tags());
        long heldMs = end - acquiredAt;
        return new ConnectionHeldIssue(
                IssueType.CONNECTION_HELD,
                IssueSeverity.WARNING,
                connection.spanId(),
                stretch.lengthMs(),
                thresholdMs,
                IssueUnit.MS,
                message(dataSource, heldMs, stretch.lengthMs(), named),
                dataSource,
                heldMs,
                stretch.lengthMs(),
                during.stream().map(SpanNode::spanId).toList());
    }

    private static String message(@Nullable String dataSource, long heldMs, long unusedMs, @Nullable SpanNode call) {
        String held = "This connection " + (dataSource == null ? "" : "of " + dataSource + " ") + "was held for "
                + heldMs + " ms and unused for " + unusedMs + " ms at a stretch";
        return call == null ? held + "." : held + ", during " + call.name() + ". No other request could use it.";
    }

    private static boolean isCall(SpanNode span) {
        // a default-mode query outside Hikari carries no jdbc. key, only its statement
        return span.startTime() != null
                && span.statement() == null
                && isOutgoing(span.kind())
                && span.tags().keySet().stream().noneMatch(key -> key.startsWith("jdbc."));
    }

    private static boolean isOutgoing(Span.Kind kind) {
        return kind == Span.Kind.CLIENT || kind == Span.Kind.PRODUCER;
    }

    private static long overlapMs(SpanNode span, Stretch stretch) {
        long start = Math.max(span.startTime().toEpochMilli(), stretch.start());
        long stop = Math.min(endOf(span), stretch.end());
        return Math.max(0, stop - start);
    }

    private static long[] timesOf(SpanNode span) {
        return new long[] {span.startTime().toEpochMilli(), endOf(span)};
    }

    private static long endOf(SpanNode span) {
        return span.startTime().toEpochMilli() + span.durationMs();
    }

    private static Stream<SpanNode> withDescendants(SpanNode span) {
        return Stream.concat(Stream.of(span), span.children().stream().flatMap(ConnectionHeld::withDescendants));
    }

    /**
     * What used each pool's connections, gathered once per trace as start and end times, sorted by start. Spans tagged
     * with the pool and spans under a connection of the pool use it, statements of an unknown pool use every pool. Both
     * JDBC modes record a statement beside its connection, tagged with the pool when Hikari runs it.
     */
    private record PoolUses(Map<String, List<long[]>> byPool, List<long[]> ofUnknownPool) {

        static PoolUses in(List<SpanNode> spans) {
            Map<String, List<long[]>> byPool = new HashMap<>();
            List<long[]> ofUnknownPool = new ArrayList<>();
            for (SpanNode span : spans) {
                String pool = DbSpans.poolOf(span.tags());
                if (DbSpans.isConnection(span)) {
                    if (pool != null) {
                        usesUnder(span).forEach(byPool.computeIfAbsent(pool, key -> new ArrayList<>())::add);
                    }
                } else if (span.startTime() != null) {
                    if (pool != null) {
                        byPool.computeIfAbsent(pool, key -> new ArrayList<>()).add(timesOf(span));
                    } else if (span.statement() != null) {
                        // the default mode tags a statement's pool only for Hikari, so this one could be any pool's
                        ofUnknownPool.add(timesOf(span));
                    }
                }
            }
            byPool.values().forEach(uses -> {
                uses.addAll(ofUnknownPool);
                uses.sort(Comparator.comparingLong(use -> use[0]));
            });
            return new PoolUses(byPool, ofUnknownPool);
        }

        /** A connection with no pool tagged shares nothing with the others, so only what ran under it is its own. */
        List<long[]> of(SpanNode connection) {
            String pool = DbSpans.poolOf(connection.tags());
            if (pool != null) {
                return byPool.get(pool);
            }
            List<long[]> uses = new ArrayList<>(ofUnknownPool);
            usesUnder(connection).forEach(uses::add);
            uses.sort(Comparator.comparingLong(use -> use[0]));
            return uses;
        }

        private static Stream<long[]> usesUnder(SpanNode connection) {
            return withDescendants(connection)
                    .filter(span -> !DbSpans.isConnection(span) && span.startTime() != null)
                    .map(ConnectionHeld::timesOf);
        }
    }

    private record Stretch(long start, long end) {

        long lengthMs() {
            return end - start;
        }

        /** The longest stretch between {@code from} and {@code to} that no use covers; {@code uses} sorted by start. */
        static Stretch longestGap(List<long[]> uses, long from, long to) {
            Stretch longest = new Stretch(from, from);
            long cursor = from;
            for (long[] use : uses) {
                if (use[0] > to) {
                    break;
                }
                if (use[0] - cursor > longest.lengthMs()) {
                    longest = new Stretch(cursor, use[0]);
                }
                cursor = Math.max(cursor, use[1]);
            }
            return to - cursor > longest.lengthMs() ? new Stretch(cursor, to) : longest;
        }
    }
}
