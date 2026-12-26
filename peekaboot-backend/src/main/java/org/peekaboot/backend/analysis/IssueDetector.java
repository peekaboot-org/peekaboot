package org.peekaboot.backend.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.peekaboot.backend.domain.api.IssueSeverity;
import org.peekaboot.backend.domain.trace.ConnectionHeldIssue;
import org.peekaboot.backend.domain.trace.IssueType;
import org.peekaboot.backend.domain.trace.IssueUnit;
import org.peekaboot.backend.domain.trace.SpanIssue;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.TraceIssue;
import org.peekaboot.backend.domain.trace.TraceTree;
import org.peekaboot.backend.text.CountFormat;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.tags.HttpSpanTags;
import org.peekaboot.backend.tracing.tags.ValidationTags;

public class IssueDetector {

    private final PeekabootTracingProperties properties;

    public IssueDetector(PeekabootTracingProperties properties) {
        properties.validate();
        this.properties = properties;
    }

    public TraceTree detectIssues(TraceTree trace) {
        Map<String, List<ConnectionHeldIssue>> heldConnections =
                ConnectionHeld.in(trace, properties.getHeldConnectionThreshold());
        SpanNode rootSpan = trace.rootSpan();
        SpanNode root = rootSpan == null ? null : withClientError(processSpan(rootSpan, false, heldConnections));
        List<SpanNode> orphans = trace.orphans().stream()
                .map(span -> processSpan(span, false, heldConnections))
                .toList();
        return trace.withSpans(root, orphans);
    }

    private SpanNode processSpan(
            SpanNode span, boolean hasParent, Map<String, List<ConnectionHeldIssue>> heldConnections) {
        List<TraceIssue> issues = new ArrayList<>();
        long selfMs = span.selfMs();
        long verySlowMs = properties.getVerySlowSpanThreshold().toMillis();
        long slowMs = properties.getSlowSpanThreshold().toMillis();
        if (selfMs >= verySlowMs) {
            issues.add(selfTimeIssue(
                    span, IssueType.VERY_SLOW, IssueSeverity.ERROR, selfMs, verySlowMs, "very-slow-span"));
        } else if (selfMs >= slowMs) {
            issues.add(selfTimeIssue(span, IssueType.SLOW, IssueSeverity.WARNING, selfMs, slowMs, "slow-span"));
        }

        long queryMs = span.durationMs();
        long slowQueryMs = properties.getSlowQueryThreshold().toMillis();
        if (DbSpans.isSqlQuery(span) && queryMs >= slowQueryMs) {
            issues.add(new SpanIssue(
                    IssueType.SLOW_QUERY,
                    IssueSeverity.WARNING,
                    span.spanId(),
                    queryMs,
                    slowQueryMs,
                    IssueUnit.MS,
                    "This query took " + queryMs + " ms, at or above the " + slowQueryMs
                            + " ms slow-query threshold."));
        }
        // a connection with a parent leaves its queries to that parent; a root or orphan head carries them itself
        if (!hasParent || !DbSpans.isConnection(span)) {
            issues.addAll(RepeatedQueries.under(span, properties.getRepeatedQueryThreshold()));
        }
        issues.addAll(heldConnections.getOrDefault(span.spanId(), List.of()));
        OptionalInt validationErrors = ValidationTags.errorCount(span.tags());
        if (validationErrors.isPresent() && span.tags().containsKey(ValidationTags.OBJECTS)) {
            issues.add(validationIssue(span, validationErrors.getAsInt()));
        }

        List<SpanNode> processedChildren = span.children().stream()
                .map(child -> processSpan(child, true, heldConnections))
                .toList();

        return span.withIssues(issues, processedChildren);
    }

    /**
     * Judges the root alone, the request the trace answers. An inner server span's 4xx answered a call
     * this application made to itself.
     */
    private static SpanNode withClientError(SpanNode root) {
        OptionalInt clientError = HttpSpanTags.clientErrorStatus(root.kind(), root.tags());
        if (clientError.isEmpty()) {
            return root;
        }
        int status = clientError.getAsInt();
        List<TraceIssue> issues = new ArrayList<>(root.issues());
        issues.add(new SpanIssue(
                IssueType.CLIENT_ERROR,
                IssueSeverity.WARNING,
                root.spanId(),
                status,
                HttpSpanTags.CLIENT_ERROR_FLOOR,
                IssueUnit.STATUS,
                "The request was answered with status " + status + "."));
        return root.withIssues(issues, root.children());
    }

    /** A form answered with its errors is the visitor's mistake handled, never a failure, so it is info. */
    private static SpanIssue validationIssue(SpanNode span, int errorCount) {
        String objects = span.tags().get(ValidationTags.OBJECTS).replace(",", ", ");
        return new SpanIssue(
                IssueType.VALIDATION_FAILED,
                IssueSeverity.INFO,
                span.spanId(),
                errorCount,
                1,
                IssueUnit.ERRORS,
                "Validation found " + CountFormat.of(errorCount, "error") + " in " + objects + ".");
    }

    private static SpanIssue selfTimeIssue(
            SpanNode span,
            IssueType type,
            IssueSeverity severity,
            long selfMs,
            long thresholdMs,
            String thresholdName) {
        return new SpanIssue(
                type,
                severity,
                span.spanId(),
                selfMs,
                thresholdMs,
                IssueUnit.MS,
                "This span spent " + selfMs + " ms in its own work, at or above the " + thresholdMs + " ms "
                        + thresholdName + " threshold.");
    }
}
