package org.peekaboot.backend.analysis;

import io.micrometer.tracing.Span;
import java.util.Map;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.AsyncTaskMarker;

/**
 * The one place that says what a span does from the application's point of view. The rules run in
 * order and the first match wins: a Kafka listener's CONSUMER span is MESSAGING before it could be
 * INCOMING, and a Redis or MongoDB command is a DATA_STORE call before it could be SQL.
 */
public final class CallTypes {

    private CallTypes() {}

    /** The call type of {@code span}; {@code asyncEntry} says it starts an async subtree whose parent is not itself async. */
    public static CallType of(SpanData span, boolean asyncEntry) {
        Span.Kind kind = span.kind();
        Map<String, String> tags = span.tags() == null ? Map.of() : span.tags();
        if (kind == Span.Kind.PRODUCER || kind == Span.Kind.CONSUMER || SpanTagShapes.hasMessagingTags(tags)) {
            return CallType.MESSAGING;
        }
        if (kind == Span.Kind.SERVER) {
            return CallType.INCOMING;
        }
        if (kind == Span.Kind.CLIENT) {
            return ofClient(span);
        }
        if (asyncEntry || AsyncTaskMarker.isMarked(tags) || isScheduledRun(span, tags)) {
            return CallType.BACKGROUND;
        }
        return CallType.APP_CODE;
    }

    /** A scheduled run is a root. Below one, the pair marks method instrumentation such as {@code @WithSpan}. */
    private static boolean isScheduledRun(SpanData span, Map<String, String> tags) {
        return span.parentId() == null && SpanTagShapes.hasScheduledTaskTags(tags);
    }

    private static CallType ofClient(SpanData span) {
        if (DbSpans.isStoreCommand(span)) {
            return CallType.DATA_STORE;
        }
        if (DbSpans.isSqlQuery(span) || DbSpans.isJdbcSpan(span)) {
            return CallType.SQL;
        }
        return CallType.OUTGOING;
    }
}
