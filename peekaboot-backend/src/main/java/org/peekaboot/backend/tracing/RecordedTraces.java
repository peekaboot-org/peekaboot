package org.peekaboot.backend.tracing;

import org.peekaboot.backend.tracing.digest.ErrorDigest;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;

/**
 * Forgets what Peekaboot recorded about the application's requests, for a setup with storage off that
 * has to drop it on demand, such as a public demo resetting its data. Insights stay.
 */
public final class RecordedTraces {

    private final InMemoryTraceStore store;
    private final ErrorDigest digest;
    private final boolean storageEnabled;

    /** {@code storageEnabled} is {@code peekaboot.storage.enabled}; while it is on, {@link #clear} refuses. */
    public RecordedTraces(InMemoryTraceStore store, ErrorDigest digest, boolean storageEnabled) {
        this.store = store;
        this.digest = digest;
        this.storageEnabled = storageEnabled;
    }

    /**
     * Drops every stored trace with its spans, logs and request details, the log lines written outside
     * any trace, and the error digest. A request in flight is stored from its next span on. A span
     * being stored while this runs can put its trace back as it stood before the clear. Spans still on their
     * way to the store, such as those of a request that ended moments before, are stored after the clear.
     *
     * @throws IllegalStateException while {@code peekaboot.storage.enabled} is on, since the trace
     *     journal on disk would restore at the next start what the clear forgot; nothing is cleared then
     */
    public void clear() {
        if (storageEnabled) {
            throw new IllegalStateException("Recorded traces cannot be cleared while peekaboot.storage.enabled is true:"
                    + " the trace journal would restore them at the next start");
        }
        store.clear();
        digest.clear();
    }
}
