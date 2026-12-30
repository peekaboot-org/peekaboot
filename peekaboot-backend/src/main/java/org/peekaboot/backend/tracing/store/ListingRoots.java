package org.peekaboot.backend.tracing.store;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.tracing.event.SpanData;

/**
 * The spans a bundle's listing rows start from, and the facts the listing's filters read, read in
 * one go by {@link TraceDataBundle#listingRoots()}.
 *
 * @param root          the span the trace hangs from, the same one {@link TraceData#rootSpan()}
 *                      names; null while the bundle stores neither a span without a parent nor
 *                      one continuing a remote caller's trace
 * @param fragment      spans are stored but the trace is not complete: pieces of a request still
 *                      running, or of one whose root is never coming (an excluded request's)
 * @param asyncEntries  the spans that start an async subtree: a member whose resolved parent is
 *                      not one. Empty for the overwhelming majority of bundles
 * @param startTime     {@link TraceData#startTime()} at the same moment
 * @param duration      {@link TraceData#duration()} at the same moment
 * @param complete      {@link TraceData#complete()} at the same moment
 * @param interrupted   {@link TraceData#interrupted()} at the same moment
 * @param failed        {@link TraceData#failed()} at the same moment
 */
public record ListingRoots(
        @Nullable SpanData root,
        boolean fragment,
        List<SpanData> asyncEntries,
        @Nullable Instant startTime,
        @Nullable Duration duration,
        boolean complete,
        boolean interrupted,
        boolean failed) {

    /** As the trace's summary counts it. Zero while the window is open. */
    public long durationMs() {
        return duration != null ? duration.toMillis() : 0L;
    }

    /**
     * The bundle's listing rows: the trace itself, plus one per async entry point it holds, so background
     * work stays findable without knowing which request triggered it. Costs nothing for a bundle with no
     * async spans, which is almost every bundle.
     *
     * <p>The trace's own row is left out while the bundle is a fragment: listing pieces of a request still
     * running, or of an excluded request whose root is never coming, puts a phantom entry in front of the
     * user that disappears again on its own. An async entry inside a fragment is real work, so it is still
     * listed as a row of its own.
     */
    public List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        if (!fragment) {
            rows.add(new Row(root, null));
        }
        for (SpanData entry : asyncEntries) {
            // a purely async bundle's entry span is its trace's own row, added above as a whole trace;
            // any other entry, and every entry of a bundle with no root, is a subtree row
            if (root != null && entry.spanId().equals(root.spanId())) {
                continue;
            }
            rows.add(new Row(null, entry));
        }
        return rows;
    }

    /**
     * One listing row: the trace itself, hanging from {@code traceRoot}, or the async subtree
     * {@code asyncEntry} starts.
     */
    public record Row(
            @Nullable SpanData traceRoot, @Nullable SpanData asyncEntry) {

        /** Whether the row is an async subtree rather than the trace itself. */
        public boolean subtree() {
            return asyncEntry != null;
        }

        /** The span the row is rooted at: the async entry, else the trace's root. */
        public @Nullable SpanData rootSpan() {
            return asyncEntry != null ? asyncEntry : traceRoot;
        }

        /** The span an async row is rooted at; null for a whole-trace row. */
        public @Nullable String subtreeRootSpanId() {
            return asyncEntry != null ? asyncEntry.spanId() : null;
        }
    }
}
