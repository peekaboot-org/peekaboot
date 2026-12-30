package org.peekaboot.backend.domain.trace;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.micrometer.tracing.Span;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.domain.trace.call.CallTarget;

/**
 * One mapped span with the children it ran.
 *
 * @param selfMs the part of {@code durationMs} no child covered, each child clipped to this span's window; a
 *     JDBC {@code connection} child covers only its wait for the pool and the time after its commit or
 *     rollback, which is that {@code connection} span's own self time
 * @param call what the span called; null where it called nothing or nothing could be read, and its shape follows
 *     {@code callType}
 * @param label what a span row reads: the name, with an HTTP request's method in upper case and its route, and a
 *     data store command with its store
 * @param target the name of the system the span called, as the Systems tab names it; null where it called none, and
 *     in a trace summary
 */
public record SpanNode(
        String spanId,
        String name,
        Span.Kind kind,
        Instant startTime,
        long durationMs,
        long selfMs,
        SpanStatus status,
        List<SpanNode> children,
        Map<String, String> tags,
        List<SpanEvent> events,
        List<TraceIssue> issues,
        @Nullable SpanExceptionInfo exception,
        SqlStatement statement,
        Long rowCount,
        boolean asyncEntry,
        CallType callType,
        @Nullable CallTarget call,
        String label,
        @Nullable String target) {

    /** Absent collections normalise to empty here, so no reader of a mapped span has to guard for null. */
    public SpanNode {
        children = children == null ? List.of() : children;
        tags = tags == null ? Map.of() : tags;
        events = events == null ? List.of() : events;
        issues = issues == null ? List.of() : issues;
    }

    /** The data source a JDBC connection span belongs to, for the reader that groups connections by it; null on any other span. */
    @JsonProperty("dataSource")
    public @Nullable String dataSource() {
        return DbSpans.isConnection(this) ? DbSpans.dataSourceName(tags) : null;
    }

    /** The issues judged for this span, with the children the same judgement already ran over. */
    public SpanNode withIssues(List<TraceIssue> newIssues, List<SpanNode> newChildren) {
        return new SpanNode(
                spanId,
                name,
                kind,
                startTime,
                durationMs,
                selfMs,
                status,
                newChildren,
                tags,
                events,
                newIssues,
                exception,
                statement,
                rowCount,
                asyncEntry,
                callType,
                call,
                label,
                target);
    }
}
