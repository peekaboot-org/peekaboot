package org.peekaboot.backend.systems.traffic;

import io.micrometer.tracing.Span;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.CallTypes;
import org.peekaboot.backend.analysis.RootActionTypes;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCall;
import org.peekaboot.backend.systems.SystemConfiguration;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.HttpSpanTags;

/**
 * What one span is counted toward: the one rule behind the live counters, the stored counts and the listing's
 * system filter, so the three agree. Incoming requests and scheduled runs are told apart as {@link RootActionTypes}
 * tells them, which the listing's type filter reads.
 */
public final class TrafficEntries {

    private TrafficEntries() {}

    /**
     * One thing a span is counted toward.
     *
     * @param call the system the span called, null for incoming traffic
     */
    public record Classified(
            TrafficKey key,
            boolean failed,
            long durationMs,
            @Nullable SystemCall call) {}

    /** Empty for a span that is no call: app code, a connection, upkeep. */
    public static List<Classified> of(
            SpanData span, boolean asyncEntry, SystemConfiguration config, SpanSystems spans) {
        if (SpanSystems.isUpkeep(span)) {
            return List.of();
        }
        CallType type = CallTypes.of(span, asyncEntry);
        return of(span, type, spans.of(span, type, config));
    }

    /** For a span that is no upkeep, with the system {@link SpanSystems#of} found for {@code type}. */
    static List<Classified> of(SpanData span, CallType type, @Nullable SystemCall call) {
        if (call != null) {
            return call.counted()
                    ? List.of(new Classified(keyOf(span, call), call.failed(), span.durationMs(), call))
                    : List.of();
        }
        if (type == CallType.INCOMING && RootActionTypes.of(span) == RootActionType.HTTP_REQUEST) {
            return incomingRequest(span);
        }
        if (type == CallType.BACKGROUND
                && span.parentId() == null
                && RootActionTypes.of(span) == RootActionType.SCHEDULED_JOB) {
            return List.of(entry(new TrafficKey.Scheduled(), span));
        }
        return List.of();
    }

    private static TrafficKey keyOf(SpanData span, SystemCall call) {
        return span.kind() == Span.Kind.CONSUMER
                ? new TrafficKey.Consumed(call.key())
                : new TrafficKey.Outgoing(call.key());
    }

    private static List<Classified> incomingRequest(SpanData span) {
        Map<String, String> tags = span.tags() == null ? Map.of() : span.tags();
        String method = HttpSpanTags.method(tags);
        String route = HttpSpanTags.route(tags);
        Classified api = entry(new TrafficKey.HttpApi(), span);
        return method == null || route == null
                ? List.of(api)
                : List.of(api, entry(new TrafficKey.Route(method, route), span));
    }

    private static Classified entry(TrafficKey key, SpanData span) {
        return new Classified(key, SpanSystems.failed(span), span.durationMs(), null);
    }
}
