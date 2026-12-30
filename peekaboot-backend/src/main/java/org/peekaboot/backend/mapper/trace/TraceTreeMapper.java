package org.peekaboot.backend.mapper.trace;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.peekaboot.backend.analysis.CallTypes;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.analysis.RootActionTypes;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.domain.trace.SpanEvent;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.SpanStatus;
import org.peekaboot.backend.domain.trace.SubtreeView;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.domain.trace.TraceTree;
import org.peekaboot.backend.mapper.trace.SpanContents.ServedSpans;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceData;

public class TraceTreeMapper {

    private final SpanContents spanContents;
    private final TraceRequests traceRequests;

    /** {@code sqlFormatter} is {@link SqlFormatter#NONE} where none is available. */
    TraceTreeMapper(
            MaskingEngine maskingEngine,
            SqlFormatter sqlFormatter,
            TraceRequests traceRequests,
            CallTargets callTargets) {
        this.spanContents = new SpanContents(maskingEngine, sqlFormatter, callTargets);
        this.traceRequests = traceRequests;
    }

    /** See {@link SpanContents#served}. */
    ServedSpans served(TraceData traceData, WireStackTraces stackTraces) {
        return spanContents.served(traceData, stackTraces);
    }

    /** See {@link SpanContents#forSummary}. */
    SpanContent forSummary(WireStackTraces stackTraces) {
        return spanContents.forSummary(stackTraces);
    }

    /** See {@link SpanContents#forIssues}. */
    SpanContent forIssues() {
        return spanContents.forIssues();
    }

    TraceTree map(TraceData traceData, SpanContent content) {
        List<SpanData> spans = treeSpans(traceData);

        Map<String, SpanData> spanById = spans.stream().collect(Collectors.toMap(SpanData::spanId, s -> s));
        Map<String, List<SpanData>> childrenByParentId = childrenByParentId(spans);

        SpanData rootSpanData = traceData.rootSpan();
        SpanNode rootSpan = null;
        List<SpanNode> orphans = List.of();
        if (rootSpanData != null) {
            // Re-parent orphan subtrees (parent not in this trace, e.g. not yet
            // exported) under the root so they don't silently vanish from the tree
            attachOrphansToRoot(spans, spanById, childrenByParentId, rootSpanData);
            rootSpan = buildSpanTree(rootSpanData, childrenByParentId, content, traceData.asyncSpanIds(), false);
        } else {
            orphans = mapOrphans(spans, spanById, childrenByParentId, content, traceData.asyncSpanIds());
        }

        Duration duration = traceData.duration();
        long durationMs = duration != null ? duration.toMillis() : 0L;
        String rootOperation = rootSpanData != null ? rootSpanData.name() : null;
        RootActionType rootActionType = RootActionTypes.of(rootSpanData);

        return new TraceTree(
                traceData.traceId(),
                traceData.run(),
                traceData.startTime(),
                durationMs,
                traceData.complete(),
                traceData.interrupted(),
                traceData.droppedSpans() > 0,
                rootActionType,
                rootOperation,
                traceRequests.of(rootSpanData),
                rootSpan,
                orphans,
                spans.size(),
                queryCountsOf(spans),
                null);
    }

    private static TraceSummary.QueryCounts queryCountsOf(List<SpanData> spans) {
        int count = 0;
        Map<String, Integer> commandCounts = new LinkedHashMap<>();
        long totalDurationMs = 0L;
        for (SpanData span : spans) {
            if (DbSpans.isSqlQuery(span)) {
                count++;
                totalDurationMs += span.durationMs();
            } else if (DbSpans.isStoreCommand(span)) {
                commandCounts.merge(SystemNames.displayNameOrNull(DbSpans.systemTag(span.tags())), 1, Integer::sum);
            }
        }
        return new TraceSummary.QueryCounts(count, commandCounts, totalDurationMs);
    }

    /**
     * The same trace seen from one of its spans: the tree built from that span's own
     * descendants, timed by their window rather than the trace's, classified from that span and
     * counted over those spans alone. What the listing's async rows render. A span no longer
     * stored maps as the whole trace: the cap can evict an entry between listing and mapping.
     * A {@link ServedSpans} comes from {@link #served} for the same {@code traceData}.
     */
    TraceTree mapSubtree(TraceData traceData, String subtreeRootSpanId, SpanContent content) {
        List<SpanData> spans = treeSpans(traceData);
        SpanData subtreeRootData = spans.stream()
                .filter(span -> subtreeRootSpanId.equals(span.spanId()))
                .findFirst()
                .orElse(null);
        if (subtreeRootData == null) {
            return map(traceData, content);
        }
        Map<String, List<SpanData>> childrenByParentId = childrenByParentId(spans);
        String parentId = subtreeRootData.parentId();
        boolean enclosed = parentId != null
                && spans.stream().anyMatch(span -> span.spanId().equals(parentId));
        // every cycle reachable from the subtree's root runs through it, and its parent edge is the way in
        if (parentId != null) {
            childrenByParentId.get(parentId).remove(subtreeRootData);
        }
        Set<String> asyncSpanIds = traceData.asyncSpanIds();
        boolean parentIsAsync = parentId != null && asyncSpanIds.contains(parentId);
        SpanNode subtreeRoot = buildSpanTree(subtreeRootData, childrenByParentId, content, asyncSpanIds, parentIsAsync);
        SubtreeTotals totals = new SubtreeTotals();
        accumulateSubtree(subtreeRoot, totals);
        return new TraceTree(
                traceData.traceId(),
                traceData.run(),
                subtreeRoot.startTime(),
                subtreeWindowMs(subtreeRoot),
                // an async row's own root is stored by construction
                true,
                false,
                traceData.droppedSpans() > 0,
                RootActionTypes.of(subtreeRootData),
                subtreeRoot.name(),
                null,
                subtreeRoot,
                List.of(),
                totals.spanCount,
                new TraceSummary.QueryCounts(totals.queryCount, totals.commandCounts, totals.queryDurationMs),
                new SubtreeView(subtreeRootSpanId, enclosed));
    }

    /** The spans with the parents the tree gives them, see {@link ConnectionNesting}. */
    private static List<SpanData> treeSpans(TraceData traceData) {
        return ConnectionNesting.regrouped(traceData.spans(), traceData.rootSpan());
    }

    /** Mutable lists: the orphan and cycle handling re-parents spans by editing them. */
    private static Map<String, List<SpanData>> childrenByParentId(List<SpanData> spans) {
        return spans.stream()
                .filter(s -> s.parentId() != null)
                .collect(Collectors.groupingBy(SpanData::parentId, Collectors.toCollection(ArrayList::new)));
    }

    private static void accumulateSubtree(SpanNode node, SubtreeTotals totals) {
        totals.spanCount++;
        if (DbSpans.isSqlQuery(node)) {
            totals.queryCount++;
            totals.queryDurationMs += node.durationMs();
        } else if (DbSpans.isStoreCommand(node)) {
            totals.commandCounts.merge(SystemNames.displayNameOrNull(DbSpans.systemTag(node.tags())), 1, Integer::sum);
        }
        for (SpanNode child : node.children()) {
            accumulateSubtree(child, totals);
        }
    }

    /** Mutable running totals for {@link #accumulateSubtree}, folded into the subtree's counts once complete. */
    private static final class SubtreeTotals {
        int spanCount;
        int queryCount;
        final Map<String, Integer> commandCounts = new LinkedHashMap<>();
        long queryDurationMs;
    }

    /**
     * The subtree's own wall-clock window. Not the root span's duration: a child can outlive
     * its parent, which is the ordering that makes this whole feature necessary.
     */
    private static long subtreeWindowMs(SpanNode root) {
        long start = startMs(root);
        long end = latestEndMs(root, start + root.durationMs());
        return Math.max(end - start, 0);
    }

    private static long latestEndMs(SpanNode node, long latest) {
        long end = Math.max(latest, startMs(node) + node.durationMs());
        for (SpanNode child : node.children()) {
            end = latestEndMs(child, end);
        }
        return end;
    }

    /** Epoch millis, zero for a span whose start was never recorded. */
    private static long startMs(SpanNode node) {
        return node.startTime() != null ? node.startTime().toEpochMilli() : 0L;
    }

    private void attachOrphansToRoot(
            List<SpanData> spans,
            Map<String, SpanData> spanById,
            Map<String, List<SpanData>> childrenByParentId,
            SpanData rootSpanData) {
        // in a cycle the root has a stored parent; cutting that edge is what ends the walk.
        // TraceData holds its root apart from `spans`, so the root need not be one of them and the group can be absent
        List<SpanData> rootSiblings =
                rootSpanData.parentId() == null ? null : childrenByParentId.get(rootSpanData.parentId());
        if (rootSiblings != null) {
            rootSiblings.remove(rootSpanData);
        }
        List<SpanData> orphans = new ArrayList<>();
        for (SpanData span : spans) {
            if (span.equals(rootSpanData)) {
                continue;
            }
            if (span.parentId() == null || !spanById.containsKey(span.parentId())) {
                orphans.add(span);
                if (span.parentId() != null) {
                    childrenByParentId.get(span.parentId()).remove(span);
                }
            }
        }
        if (!orphans.isEmpty()) {
            childrenByParentId
                    .computeIfAbsent(rootSpanData.spanId(), k -> new ArrayList<>())
                    .addAll(orphans);
        }
    }

    /**
     * The stored subtrees of a trace whose root is null, earliest start first: every span whose
     * parent is not stored heads one. A trace that is nothing but a cycle has no such span, so its
     * earliest-created span heads it, its parent edge cut to end the walk. A trace without spans has
     * none.
     */
    private List<SpanNode> mapOrphans(
            List<SpanData> spans,
            Map<String, SpanData> spanById,
            Map<String, List<SpanData>> childrenByParentId,
            SpanContent content,
            Set<String> asyncSpanIds) {
        if (spans.isEmpty()) {
            return List.of();
        }
        List<SpanData> heads = spans.stream()
                .filter(span -> span.parentId() == null || !spanById.containsKey(span.parentId()))
                .collect(Collectors.toCollection(ArrayList::new));
        if (heads.isEmpty()) {
            SpanData first = spans.getFirst();
            childrenByParentId.get(first.parentId()).remove(first);
            heads.add(first);
        }
        return heads.stream()
                .sorted(Comparator.comparing(SpanData::startTime, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(head -> buildSpanTree(head, childrenByParentId, content, asyncSpanIds, false))
                .toList();
    }

    private SpanNode buildSpanTree(
            SpanData spanData,
            Map<String, List<SpanData>> childrenByParentId,
            SpanContent content,
            Set<String> asyncSpanIds,
            boolean parentIsAsync) {
        boolean isAsync = asyncSpanIds.contains(spanData.spanId());
        boolean asyncEntry = isAsync && !parentIsAsync;
        List<SpanData> childSpans = childrenByParentId.getOrDefault(spanData.spanId(), List.of());
        List<SpanNode> children = childSpans.stream()
                .sorted(Comparator.comparing(SpanData::startTime, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(child -> buildSpanTree(child, childrenByParentId, content, asyncSpanIds, isAsync))
                .toList();

        SpanStatus status = spanData.hasError() ? SpanStatus.ERROR : SpanStatus.OK;

        CallType callType = CallTypes.of(spanData, asyncEntry);
        return new SpanNode(
                spanData.spanId(),
                spanData.name(),
                spanData.kind(),
                spanData.startTime(),
                spanData.durationMs(),
                SelfTimes.selfMs(spanData, SelfTimes.liftingConnectionChildren(childSpans, childrenByParentId)),
                status,
                children,
                content.tags(spanData),
                mapEvents(spanData),
                List.of(), // issues added by IssueDetector
                content.exception(spanData),
                content.statement(spanData),
                content.rowCount(spanData.spanId()),
                asyncEntry,
                callType,
                content.callTarget(spanData, callType),
                spanContents.label(spanData, callType));
    }

    private static List<SpanEvent> mapEvents(SpanData spanData) {
        if (spanData.events() == null) {
            return List.of();
        }
        return spanData.events().stream()
                .map(e -> new SpanEvent(e.name(), e.timestamp()))
                .toList();
    }
}
