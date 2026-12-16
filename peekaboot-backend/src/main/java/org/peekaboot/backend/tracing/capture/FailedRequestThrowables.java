package org.peekaboot.backend.tracing.capture;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The exceptions requests failed with, each linked to the span it failed under, for the line the
 * container logs once the request's span is no longer current. A throwable is matched by identity,
 * never by {@code equals}, so an equal failure of another request never borrows this one's trace.
 * An entry whose throwable was garbage collected is dropped at the next recording. A throwable that
 * outlives its request, a cached instance or a shared cause, links any later untraced line that logs
 * it to the last request that failed with it: identity is the only link the container's line offers.
 */
public final class FailedRequestThrowables {

    private final Map<IdentityKey, SpanRef> spans = new HashMap<>();
    private final ReferenceQueue<Throwable> collected = new ReferenceQueue<>();

    /** Records the failure and every cause in its chain; a throwable recorded again takes the latest span. */
    public synchronized void record(Throwable failure, String traceId, @Nullable String spanId) {
        removeCollected();
        SpanRef span = new SpanRef(traceId, spanId);
        for (Throwable throwable : chainOf(failure)) {
            spans.put(new IdentityKey(throwable, collected), span);
        }
    }

    /** The span of the first throwable in {@code logged}'s chain that a failed request recorded. */
    public synchronized @Nullable SpanRef find(Throwable logged) {
        for (Throwable throwable : chainOf(logged)) {
            SpanRef span = spans.get(new IdentityKey(throwable, null));
            if (span != null) {
                return span;
            }
        }
        return null;
    }

    synchronized int size() {
        return spans.size();
    }

    private void removeCollected() {
        for (Object key = collected.poll(); key != null; key = collected.poll()) {
            spans.remove(key);
        }
    }

    private static List<Throwable> chainOf(Throwable throwable) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Throwable> chain = new ArrayList<>();
        for (Throwable link = throwable; link != null && seen.add(link); link = link.getCause()) {
            chain.add(link);
        }
        return chain;
    }

    /** Where a request failed: its trace and the span the failure passed through. */
    public record SpanRef(String traceId, @Nullable String spanId) {}

    /**
     * Equal only to a key for the same throwable, so a cleared key, whose referent is gone, is equal
     * to itself alone and is still found for removal.
     */
    private static final class IdentityKey extends WeakReference<Throwable> {

        private final int hash;

        IdentityKey(Throwable throwable, @Nullable ReferenceQueue<Throwable> queue) {
            super(throwable, queue);
            this.hash = System.identityHashCode(throwable);
        }

        @Override
        @SuppressWarnings("ReferenceEquality") // Throwable.equals may be overridden
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof IdentityKey key)) {
                return false;
            }
            Throwable referent = get();
            return referent != null && referent == key.get();
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
