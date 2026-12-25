package org.peekaboot.backend.domain.trace;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.api.IssueSeverity;

/**
 * A JDBC connection held while nothing used it for at least the held-connection threshold at a stretch.
 *
 * @param spanId the connection span
 * @param value the longest stretch the connection sat unused, in ms, the same number as {@code unusedMs}
 * @param dataSource the connection's data source name; null where the instrumentation recorded none
 * @param heldMs from the connection's first acquired event to its end
 * @param unusedMs the longest stretch inside that window with no span of the same pool running
 * @param callSpanIds the other calls running during that stretch, by start time; empty where none did
 */
public record ConnectionHeldIssue(
        IssueType type,
        IssueSeverity severity,
        String spanId,
        long value,
        long threshold,
        IssueUnit unit,
        String message,
        @Nullable String dataSource,
        long heldMs,
        long unusedMs,
        List<String> callSpanIds)
        implements TraceIssue {

    public ConnectionHeldIssue {
        callSpanIds = callSpanIds == null ? List.of() : callSpanIds;
    }
}
