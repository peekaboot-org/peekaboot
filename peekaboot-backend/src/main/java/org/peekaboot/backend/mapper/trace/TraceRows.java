package org.peekaboot.backend.mapper.trace;

import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.IssueDetector;
import org.peekaboot.backend.domain.api.TraceView;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.TraceIssue;
import org.peekaboot.backend.domain.trace.TraceLog;
import org.peekaboot.backend.domain.trace.TraceResource;
import org.peekaboot.backend.domain.trace.TraceTree;
import org.peekaboot.backend.mapper.trace.SpanContents.ServedSpans;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.peekaboot.backend.tracing.store.CapturedLogs;
import org.peekaboot.backend.tracing.store.TraceData;
import org.peekaboot.backend.tracing.store.TraceDataBundle;

/** Maps a stored bundle with the mappers {@link TraceResources} built, to one row or to its issue types alone. */
final class TraceRows {

    private final TraceTreeMapper traceTreeMapper;
    private final IssueDetector issueDetector;
    private final TraceLogMapper traceLogMapper;
    private final TraceSummaries traceSummaries;
    private final TraceDetails traceDetails;
    private final WireStackTraces stackTraces;

    TraceRows(
            TraceTreeMapper traceTreeMapper,
            IssueDetector issueDetector,
            TraceLogMapper traceLogMapper,
            TraceSummaries traceSummaries,
            TraceDetails traceDetails,
            WireStackTraces stackTraces) {
        this.traceTreeMapper = traceTreeMapper;
        this.issueDetector = issueDetector;
        this.traceLogMapper = traceLogMapper;
        this.traceSummaries = traceSummaries;
        this.traceDetails = traceDetails;
        this.stackTraces = stackTraces;
    }

    /** See {@link TraceResources#row}. */
    TraceResource of(
            TraceDataBundle bundle, @Nullable String subtreeRootSpanId, TraceView view, SystemCatalogues catalogues) {
        TraceData traceData = bundle.snapshot();
        boolean full = view == TraceView.FULL;
        // spans and logs repeat one stack trace, so a row folds each distinct text once
        WireStackTraces rowStackTraces = stackTraces.forOneRow();
        // a summary serves no span, so its tree pays for no tag masked and no statement laid out
        @Nullable ServedSpans served = full ? traceTreeMapper.served(traceData, rowStackTraces, catalogues) : null;
        SpanContent content = served != null ? served : traceTreeMapper.forSummary(rowStackTraces);
        TraceTree tree = issueDetector.detectIssues(
                subtreeRootSpanId == null
                        ? traceTreeMapper.map(traceData, content)
                        : traceTreeMapper.mapSubtree(traceData, subtreeRootSpanId, content));
        boolean whole = tree.subtree() == null;
        // an @Async task may log meanwhile, so the counts and the list come from one read
        CapturedLogs captured = bundle.capturedLogs();
        UnaryOperator<String> spanOf = TraceLogMapper.resolvingOnce(bundle);
        List<LogCapturedEvent> logs =
                whole ? captured.logs() : TraceLogMapper.logsWithin(tree.rootSpan(), spanOf, captured.logs());
        List<TraceLog> mapped = traceLogMapper.map(
                spanOf,
                full ? logs : logs.stream().filter(LogCapturedEvent::isError).toList(),
                rowStackTraces);
        TraceFacts facts = new TraceFacts(
                // the store's flag covers the enclosing request, which a subtree row does not report
                whole && traceData.failed(),
                logs,
                full ? TraceLogMapper.errorsAmong(logs, mapped) : mapped,
                traceData.droppedSpans(),
                captured.droppedLogs());
        return new TraceResource(
                traceSummaries.of(tree, facts),
                served != null ? traceDetails.of(bundle, traceData, served, tree, mapped) : null);
    }

    /** See {@link TraceResources#issueTypes}. */
    Set<IssueType> issueTypes(TraceDataBundle bundle) {
        TraceTree tree =
                issueDetector.detectIssues(traceTreeMapper.map(bundle.snapshot(), traceTreeMapper.forIssues()));
        return TraceSummaries.issuesOf(tree).stream().map(TraceIssue::type).collect(Collectors.toUnmodifiableSet());
    }
}
