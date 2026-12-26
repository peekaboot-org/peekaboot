package org.peekaboot.backend.tracing.capture;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.ServletException;
import java.lang.ref.WeakReference;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.capture.FailedRequestThrowables.SpanRef;

class FailedRequestThrowablesTest {

    private static final SpanRef FAILED_REQUEST = new SpanRef("cafebabecafebabecafebabecafebabe", "deadbeefdeadbeef");
    private static final SpanRef OTHER_REQUEST = new SpanRef("0123456789abcdef0123456789abcdef", "0123456789abcdef");

    private final FailedRequestThrowables failures = new FailedRequestThrowables();

    @Test
    void findsTheRecordedFailure() {
        IllegalStateException failure = new IllegalStateException("gateway unreachable");

        record(failure, FAILED_REQUEST);

        assertThat(failures.find(failure)).isEqualTo(FAILED_REQUEST);
    }

    /** Tomcat logs the root cause of the ServletException the filter saw. */
    @Test
    void findsARecordedCauseOfTheLoggedThrowable() {
        IllegalStateException root = new IllegalStateException("gateway unreachable");

        record(new ServletException("Request processing failed", root), FAILED_REQUEST);

        assertThat(failures.find(root)).isEqualTo(FAILED_REQUEST);
    }

    @Test
    void findsTheRecordedChainFromAWrapperTheLoggerAdded() {
        IllegalStateException root = new IllegalStateException("gateway unreachable");

        record(root, FAILED_REQUEST);

        assertThat(failures.find(new ServletException("wrapped on the way out", root)))
                .isEqualTo(FAILED_REQUEST);
    }

    @Test
    void anUnrelatedThrowableFindsNothing() {
        record(new IllegalStateException("gateway unreachable"), FAILED_REQUEST);

        assertThat(failures.find(new IllegalStateException("gateway unreachable")))
                .isNull();
    }

    /** An equals that matches another request's failure must not link a line to that request's trace. */
    @Test
    void anEqualButDistinctThrowableFindsNothing() {
        record(new ValueException("out of stock"), FAILED_REQUEST);

        ValueException sameValue = new ValueException("out of stock");

        assertThat(failures.find(sameValue)).isNull();
    }

    @Test
    void theLatestRecordingOfAThrowableWins() {
        IllegalStateException shared = new IllegalStateException("cached and rethrown");

        record(shared, OTHER_REQUEST);
        record(shared, FAILED_REQUEST);

        assertThat(failures.find(shared)).isEqualTo(FAILED_REQUEST);
    }

    @Test
    void aCyclicCauseChainEnds() {
        IllegalStateException first = new IllegalStateException("first");
        IllegalStateException second = new IllegalStateException("second");
        first.initCause(second);
        second.initCause(first);
        SelfCausedException selfCaused = new SelfCausedException();

        record(first, FAILED_REQUEST);
        record(selfCaused, OTHER_REQUEST);

        assertThat(failures.find(second)).isEqualTo(FAILED_REQUEST);
        assertThat(failures.find(new IllegalStateException("unrelated"))).isNull();
        assertThat(failures.find(selfCaused)).isEqualTo(OTHER_REQUEST);
    }

    @SuppressWarnings("PMD.DoNotCallGarbageCollectionExplicitly") // the test is about what the collector reclaims
    @Test
    void anEntryWhoseThrowableWasCollectedIsDroppedAtTheNextRecording() {
        WeakReference<Throwable> sentinel = recordWithoutKeepingTheThrowable();

        Throwable next = new IllegalStateException("next failure");
        // The reference handler queues the cleared key after the GC returns, so poll the outcome.
        for (int round = 0; round < 50 && (sentinel.get() != null || failures.size() != 1); round++) {
            System.gc();
            record(next, OTHER_REQUEST);
            sleepBriefly();
        }

        assertThat(sentinel.get())
                .as("the throwable was not collected, -XX:+DisableExplicitGC is the likely cause")
                .isNull();
        assertThat(failures.size()).as("entries after recording again").isEqualTo(1);
        assertThat(failures.find(next)).isEqualTo(OTHER_REQUEST);
    }

    private static void sleepBriefly() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private WeakReference<Throwable> recordWithoutKeepingTheThrowable() {
        Throwable failure = new IllegalStateException("gone after this request");
        record(failure, FAILED_REQUEST);
        return new WeakReference<>(failure);
    }

    private void record(Throwable failure, SpanRef span) {
        failures.record(failure, span.traceId(), span.spanId());
    }

    /** Equal by message, the way a value-style exception or Lombok's {@code @EqualsAndHashCode} makes it. */
    @SuppressWarnings("ThrowableEqualsHashCode") // the discouraged override is the case under test
    private static final class ValueException extends RuntimeException {

        ValueException(String message) {
            super(message);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ValueException value && Objects.equals(getMessage(), value.getMessage());
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(getMessage());
        }
    }

    /** {@code Throwable.initCause} refuses only this cycle, so it lives in an overridden {@code getCause}. */
    private static final class SelfCausedException extends RuntimeException {

        @Override
        public synchronized Throwable getCause() {
            return this;
        }
    }
}
