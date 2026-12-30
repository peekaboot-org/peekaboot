package org.peekaboot.backend.tracing.store;

import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.peekaboot.backend.tracing.event.SpanData;

/** What counts the app's traffic as it happens. It hears live capture alone, never a replay of stored traces. */
public interface TrafficFeed {

    TrafficFeed NONE = new TrafficFeed() {
        @Override
        public void spanFinished(SpanData span) {
            // counts nothing
        }

        @Override
        public void requestCompleted(RequestCompletedEvent request) {
            // counts nothing
        }
    };

    /** Called on the thread that exported the span, so it must not block. */
    void spanFinished(SpanData span);

    void requestCompleted(RequestCompletedEvent request);
}
