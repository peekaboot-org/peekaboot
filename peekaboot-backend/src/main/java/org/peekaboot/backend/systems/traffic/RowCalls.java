package org.peekaboot.backend.systems.traffic;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCall;
import org.peekaboot.backend.systems.SystemConfiguration;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.tracing.store.TraceDataBundle;

/**
 * The systems one listing row calls, either way, each with whether a call to it failed. The one test behind a
 * stored count of rows and the listing's system filter, so a number equals the rows its link lists.
 */
public final class RowCalls {

    private final Map<SystemKey, Boolean> systems = new HashMap<>();

    /**
     * The calls within the row rooted at {@code subtreeRootSpanId}, or within the whole trace where that is null,
     * judged as {@link TrafficEntries#of} judges a span.
     */
    public static RowCalls within(
            TraceDataBundle bundle, @Nullable String subtreeRootSpanId, SystemConfiguration config, SpanSystems spans) {
        RowCalls rowCalls = new RowCalls();
        bundle.forEachSpan(
                subtreeRootSpanId,
                (span, asyncEntry) ->
                        TrafficEntries.of(span, asyncEntry, config, spans).forEach(rowCalls::add));
        return rowCalls;
    }

    RowCalls() {
        // the whole trace's calls are added by the pass that counts them
    }

    void add(TrafficEntries.Classified entry) {
        SystemCall call = entry.call();
        if (call != null) {
            systems.merge(call.key(), entry.failed(), Boolean::logicalOr);
        }
    }

    /** Whether the row holds a call to {@code system}, a failed one where {@code failedOnly}. */
    public boolean calls(SystemKey system, boolean failedOnly) {
        Boolean failed = systems.get(system);
        return failed != null && (!failedOnly || failed);
    }

    void forEachSystem(BiConsumer<SystemKey, Boolean> visit) {
        systems.forEach(visit);
    }
}
