package org.peekaboot.backend.systems.traffic;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCall;
import org.peekaboot.backend.systems.SystemConfiguration;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.tracing.store.TraceDataBundle;

/**
 * The systems one listing row calls, either way, and the brokers it consumes from, each with whether a call to it
 * failed. The one test behind a stored count of rows and the listing's system and consumed filters, so a number
 * equals the rows its link lists.
 */
public final class RowCalls {

    private final Map<SystemKey, Boolean> systems = new HashMap<>();
    private final Map<SystemKey, Boolean> consumed = new HashMap<>();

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
            if (entry.key() instanceof TrafficKey.Consumed(SystemKey broker)) {
                consumed.merge(broker, entry.failed(), Boolean::logicalOr);
            }
        }
    }

    /** Whether the row holds a call to {@code system}, a failed one where {@code failedOnly}. */
    public boolean calls(SystemKey system, boolean failedOnly) {
        Boolean failed = systems.get(system);
        return failed != null && (!failedOnly || failed);
    }

    /**
     * Whether the row holds a consumer span of {@code broker}, a failed one where {@code failedOnly}. Read off the
     * span's direction and not the row's root, as a consumer span joins the trace of the request that sent to it.
     */
    public boolean consumes(SystemKey broker, boolean failedOnly) {
        Boolean failed = consumed.get(broker);
        return failed != null && (!failedOnly || failed);
    }

    void forEachConsumedBroker(Consumer<SystemKey> visit) {
        consumed.keySet().forEach(visit);
    }

    void forEachSystem(Consumer<SystemKey> visit) {
        systems.keySet().forEach(visit);
    }
}
