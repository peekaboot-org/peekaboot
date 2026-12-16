package org.peekaboot.backend.mapper.trace;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.tracing.event.SpanData;

/**
 * How long a span worked itself, the time its SLOW and VERY_SLOW issues judge: its duration less what its
 * children cover, where a JDBC connection covers only its wait for the pool and the time after its commit or rollback.
 * The statements of a connection count as the parent's children, beside the connection or under it
 * (see {@link #liftingConnectionChildren}), so the time they cover is not the parent's own.
 */
final class SelfTimes {

    /** datasource-micrometer's {@code JdbcEvents} on a connection span. */
    private static final Set<String> ACQUIRED = Set.of("acquired");

    private static final Set<String> COMMIT_OR_ROLLBACK = Set.of("commit", "rollback");

    private record Range(Instant from, Instant to) {}

    private SelfTimes() {}

    /**
     * Counted in nanoseconds and cut to milliseconds once, so sub-millisecond gaps add up as they
     * do in the duration. Zero for a span without both ends, whose duration is unknown too.
     */
    static long selfMs(SpanData span, List<SpanData> children) {
        Instant start = span.startTime();
        Instant end = span.endTime();
        if (start == null || end == null || !end.isAfter(start)) {
            return 0L;
        }
        long totalNanos = Duration.between(start, end).toNanos();
        long selfNanos = DbSpans.isConnection(span)
                ? unionNanos(start, totalNanos, connectionEdges(span))
                : totalNanos - unionNanos(start, totalNanos, coverage(children));
        return Duration.ofNanos(selfNanos).toMillis();
    }

    /**
     * The children with the children of each connection among them added, so a statement
     * datasource-micrometer nests under its connection covers the parent as one beside it does.
     */
    static List<SpanData> liftingConnectionChildren(
            List<SpanData> children, Map<String, List<SpanData>> childrenByParentId) {
        List<SpanData> lifted = new ArrayList<>(children);
        for (SpanData child : children) {
            if (DbSpans.isConnection(child)) {
                lifted.addAll(childrenByParentId.getOrDefault(child.spanId(), List.of()));
            }
        }
        return lifted;
    }

    private static List<Range> coverage(List<SpanData> children) {
        List<Range> ranges = new ArrayList<>();
        for (SpanData child : children) {
            if (child.startTime() == null || child.endTime() == null) {
                continue;
            }
            if (DbSpans.isConnection(child)) {
                // the transaction between the edges is the parent's own work
                ranges.addAll(connectionEdges(child));
            } else {
                ranges.add(new Range(child.startTime(), child.endTime()));
            }
        }
        return ranges;
    }

    /**
     * The pool wait up to the first {@code acquired} event and the tail after the last {@code commit} or
     * {@code rollback}, each clipped to the connection's window and absent without its event.
     */
    private static List<Range> connectionEdges(SpanData connection) {
        Instant start = connection.startTime();
        Instant end = connection.endTime();
        List<Range> edges = new ArrayList<>();
        eventTimes(connection, ACQUIRED)
                .min(Comparator.naturalOrder())
                .ifPresent(acquired -> edges.add(new Range(start, within(acquired, start, end))));
        eventTimes(connection, COMMIT_OR_ROLLBACK)
                .max(Comparator.naturalOrder())
                .ifPresent(ended -> edges.add(new Range(within(ended, start, end), end)));
        return edges;
    }

    private static Stream<Instant> eventTimes(SpanData span, Set<String> names) {
        List<SpanData.Event> events = span.events() == null ? List.of() : span.events();
        return events.stream().filter(event -> names.contains(event.name())).map(SpanData.Event::timestamp);
    }

    private static Instant within(Instant at, Instant from, Instant to) {
        if (at.isBefore(from)) {
            return from;
        }
        return at.isAfter(to) ? to : at;
    }

    /** The time the ranges cover inside the window, each clipped to it and overlaps counted once. */
    private static long unionNanos(Instant start, long totalNanos, List<Range> ranges) {
        List<Range> byStart =
                ranges.stream().sorted(Comparator.comparing(Range::from)).toList();
        long covered = 0L;
        long reach = 0L;
        for (Range range : byStart) {
            long from = Math.max(reach, Duration.between(start, range.from()).toNanos());
            long to = Math.min(totalNanos, Duration.between(start, range.to()).toNanos());
            if (to > from) {
                covered += to - from;
                reach = to;
            }
        }
        return covered;
    }
}
