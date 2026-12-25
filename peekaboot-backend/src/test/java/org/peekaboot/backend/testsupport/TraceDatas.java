package org.peekaboot.backend.testsupport;

import static org.peekaboot.backend.tracing.store.UnstoredBundles.UNFILED;
import static org.peekaboot.backend.tracing.store.UnstoredBundles.bundle;

import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceData;
import org.peekaboot.backend.tracing.store.TraceDataBundle;

/**
 * Builds {@link TraceData} the way the store does: the spans go through a
 * {@link TraceDataBundle} with no cap, so the snapshot carries the root the bundle chooses and
 * the spans in creation order, whatever order a test lists them in.
 */
public final class TraceDatas {

    private TraceDatas() {}

    public static TraceData of(String traceId, SpanData... spans) {
        return capped(traceId, Integer.MAX_VALUE, spans);
    }

    /** Such a trace with the span cap at {@code maxSpans}, so the oldest spans beyond it are dropped. */
    public static TraceData capped(String traceId, int maxSpans, SpanData... spans) {
        TraceDataBundle bundle = bundle(traceId, maxSpans, Integer.MAX_VALUE);
        for (SpanData span : spans) {
            bundle.addSpan(span, UNFILED);
        }
        return bundle.snapshot();
    }
}
