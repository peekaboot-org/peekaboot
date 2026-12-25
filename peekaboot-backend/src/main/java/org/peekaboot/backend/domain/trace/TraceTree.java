package org.peekaboot.backend.domain.trace;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.tracing.store.TraceData;

/**
 * One mapped trace as {@code TraceResources} assembles it: the judged span tree and what the
 * summary reads off the spans. Never served as it is.
 *
 * @param run      the start of the trace's run; see {@link TraceData#run()}
 * @param interrupted see {@link TraceData#interrupted()}
 * @param truncated the span cap evicted spans, see {@link TraceData#droppedSpans()}; what is left cannot prove a span idle
 * @param request  the root's HTTP request; null where the root is no HTTP request or has not arrived
 * @param rootSpan the span tree; null while the trace is incomplete, and on a complete trace whose root the span cap evicted
 * @param orphans  the stored subtrees while {@code rootSpan} is null, earliest start first; empty otherwise
 * @param spanCount the spans stored, or on a subtree the subtree's own
 * @param subtree  null for a whole trace; set where this is one async subtree of it
 */
public record TraceTree(
        String traceId,
        @Nullable Instant run,
        @Nullable Instant startTime,
        long durationMs,
        boolean complete,
        boolean interrupted,
        boolean truncated,
        RootActionType rootActionType,
        String rootOperation,
        TraceSummary.@Nullable Request request,
        @Nullable SpanNode rootSpan,
        List<SpanNode> orphans,
        int spanCount,
        TraceSummary.QueryCounts queries,
        @Nullable SubtreeView subtree) {

    /** The span tree and the orphans replaced, once their issues are judged. */
    public TraceTree withSpans(SpanNode newRootSpan, List<SpanNode> newOrphans) {
        return new TraceTree(
                traceId,
                run,
                startTime,
                durationMs,
                complete,
                interrupted,
                truncated,
                rootActionType,
                rootOperation,
                request,
                newRootSpan,
                newOrphans,
                spanCount,
                queries,
                subtree);
    }
}
