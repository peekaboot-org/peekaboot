package org.peekaboot.backend.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.peekaboot.backend.testsupport.Logs.untraced;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.testsupport.FailedTraces;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.digest.ErrorDigest;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.backend.tracing.store.TraceDataBundle;
import org.peekaboot.backend.tracing.store.TraceInput;
import org.peekaboot.backend.tracing.store.TraceInputs;

class RecordedTracesTest {

    private static final Instant START = Instant.parse("2026-12-16T10:00:00Z");

    private final InMemoryTraceStore store = TraceStores.withDefaults();
    private final ErrorDigest digest = new ErrorDigest();
    private final TraceInputs inputs = FailedTraces.recorder(store, digest).liveInputs();

    @Test
    void clearForgetsTracesLogsAndTheErrorDigest() {
        failedRequest("e1");
        store.addLog(untraced().saying("startup").build());

        withStorageOff().clear();

        assertThat(store.storedTraces()).isEmpty();
        assertThat(store.untracedLogs()).isEmpty();
        assertThat(digest.entries()).isEmpty();
    }

    @Test
    void aRequestAfterTheClearIsRecorded() {
        failedRequest("e1");

        withStorageOff().clear();
        failedRequest("e2");

        assertThat(store.storedTraces()).extracting(TraceDataBundle::traceId).containsExactly("e2");
        assertThat(digest.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.count()).isEqualTo(1);
            assertThat(entry.lastTraceId()).isEqualTo("e2");
        });
    }

    /** The trace journal would restore at the next start what the clear forgot, so nothing is cleared. */
    @Test
    void clearRefusesWhileStorageIsOn() {
        failedRequest("e1");

        assertThatIllegalStateException()
                .isThrownBy(() -> new RecordedTraces(store, digest, true).clear())
                .withMessage("Recorded traces cannot be cleared while peekaboot.storage.enabled is true:"
                        + " the trace journal would restore them at the next start");
        assertThat(store.storedTraces()).extracting(TraceDataBundle::traceId).containsExactly("e1");
        assertThat(digest.entries()).hasSize(1);
    }

    private RecordedTraces withStorageOff() {
        return new RecordedTraces(store, digest, false);
    }

    private void failedRequest(String traceId) {
        inputs.accept(new TraceInput.SpanArrived(FailedTraces.root(traceId, START, 500)));
    }
}
