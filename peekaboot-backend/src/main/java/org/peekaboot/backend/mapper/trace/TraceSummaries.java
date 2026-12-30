package org.peekaboot.backend.mapper.trace;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.Hotspots;
import org.peekaboot.backend.analysis.SpanWalk;
import org.peekaboot.backend.analysis.SpanWalk.Visit;
import org.peekaboot.backend.analysis.TraceCauses;
import org.peekaboot.backend.analysis.TraceReasons;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.TraceIssue;
import org.peekaboot.backend.domain.trace.TraceOutcome;
import org.peekaboot.backend.domain.trace.TraceReason;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.domain.trace.TraceTree;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;

/** A trace's summary, built from the judged tree and the facts the store holds beside it. */
final class TraceSummaries {

    private final long slowTraceThresholdMs;

    TraceSummaries(PeekabootTracingProperties properties) {
        this.slowTraceThresholdMs = properties.getSlowTraceThreshold().toMillis();
    }

    TraceSummary of(TraceTree tree, TraceFacts facts) {
        List<Visit> visits = SpanWalk.visits(tree.rootSpan(), tree.orphans());
        List<TraceReason> reasons = TraceReasons.of(tree, visits, facts.errorLogs(), slowTraceThresholdMs);
        boolean failed = facts.storeFailed()
                || reasons.stream().anyMatch(reason -> reason.kind().failure());
        return new TraceSummary(
                tree.traceId(),
                tree.startTime(),
                tree.durationMs(),
                tree.complete(),
                tree.run(),
                tree.rootActionType(),
                tree.rootOperation(),
                rootLabelOf(tree),
                tree.request(),
                TraceOutcome.of(tree.complete(), tree.interrupted(), failed),
                // read after the mapping, see TraceReads
                List.of(),
                reasons,
                TraceCauses.of(visits, facts.errorLogs()),
                issuesOf(visits),
                Hotspots.of(visits),
                countsOf(tree, facts),
                tree.subtree());
    }

    private static @Nullable String rootLabelOf(TraceTree tree) {
        SpanNode root = tree.rootSpan();
        return root == null ? null : root.label();
    }

    /** Every issue of the judged tree, each span's before its children's. */
    static List<TraceIssue> issuesOf(TraceTree tree) {
        return issuesOf(SpanWalk.visits(tree.rootSpan(), tree.orphans()));
    }

    private static List<TraceIssue> issuesOf(List<Visit> visits) {
        return visits.stream().flatMap(visit -> visit.span().issues().stream()).toList();
    }

    private static TraceSummary.Counts countsOf(TraceTree tree, TraceFacts facts) {
        List<LogCapturedEvent> logs = facts.logs();
        int errors = (int) logs.stream().filter(LogCapturedEvent::isError).count();
        int warnings = (int) logs.stream().filter(LogCapturedEvent::isWarn).count();
        return new TraceSummary.Counts(
                tree.spanCount(),
                tree.queries(),
                new TraceSummary.LogCounts(logs.size(), errors, warnings),
                facts.droppedSpans(),
                facts.droppedLogs());
    }
}
