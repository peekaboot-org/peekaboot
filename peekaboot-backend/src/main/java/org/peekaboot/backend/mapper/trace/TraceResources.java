package org.peekaboot.backend.mapper.trace;

import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.IssueDetector;
import org.peekaboot.backend.domain.api.TraceView;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.TraceResource;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceDataBundle;

/**
 * Turns a stored bundle into the trace the API serves, whole or as one listing row. Every mapper is
 * built here rather than injected, as in {@code ActuatorInsightsService}, so this is the one place
 * the masking policy enters the trace pipeline.
 */
public final class TraceResources {

    private final TraceRequests traceRequests;
    private final TraceRows traceRows;
    private final SystemCatalogues systemCatalogues;

    public TraceResources(
            MaskingEngine maskingEngine,
            SqlFormatter sqlFormatter,
            PeekabootTracingProperties tracingProperties,
            StackTraceRules stackTraceRules,
            CallTargets callTargets,
            SystemCatalogues systemCatalogues) {
        this.systemCatalogues = systemCatalogues;
        this.traceRequests = new TraceRequests(maskingEngine);
        WireStackTraces stackTraces = new WireStackTraces(maskingEngine, stackTraceRules);
        this.traceRows = new TraceRows(
                new TraceTreeMapper(maskingEngine, sqlFormatter, traceRequests, callTargets, systemCatalogues),
                new IssueDetector(tracingProperties),
                new TraceLogMapper(maskingEngine, stackTraces),
                new TraceSummaries(tracingProperties),
                new TraceDetails(maskingEngine),
                stackTraces);
    }

    /** The request a root span answered as a summary names it, without mapping its trace. */
    public TraceSummary.@Nullable Request requestOf(@Nullable SpanData root) {
        return traceRequests.of(root);
    }

    /**
     * The types of the issues the whole trace raises, judged as its summary's are, without mapping
     * that summary. The spans are read once and no log is. Only the types leave, so nothing is masked
     * but the statements, which a summary compares by their masked text.
     */
    public Set<IssueType> issueTypes(TraceDataBundle bundle) {
        return traceRows.issueTypes(bundle);
    }

    /** The whole trace, its summary and its data. */
    public TraceResource trace(TraceDataBundle bundle) {
        return row(bundle, null, TraceView.FULL);
    }

    /**
     * One listing row, the whole trace or the async subtree {@code subtreeRootSpanId} names. A subtree
     * whose entry span was evicted since the listing maps as the whole trace.
     */
    public TraceResource row(TraceDataBundle bundle, @Nullable String subtreeRootSpanId, TraceView view) {
        return row(bundle, subtreeRootSpanId, view, systemCatalogues.perRequest());
    }

    /** As {@link #row(TraceDataBundle, String, TraceView)}, for a listing whose rows share {@code catalogues}. */
    public TraceResource row(
            TraceDataBundle bundle, @Nullable String subtreeRootSpanId, TraceView view, SystemCatalogues catalogues) {
        return traceRows.of(bundle, subtreeRootSpanId, view, catalogues);
    }
}
