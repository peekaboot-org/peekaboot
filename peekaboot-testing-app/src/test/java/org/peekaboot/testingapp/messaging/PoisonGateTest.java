package org.peekaboot.testingapp.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PoisonGateTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-14T10:00:00Z"));

    private final PoisonGate gate = new PoisonGate(now::get);

    @Test
    void aSecondPoisonWaitsUntilTheFirstIsDeadLettered() {
        assertThat(gate.tryAdmit()).isTrue();
        assertThat(gate.tryAdmit()).isFalse();

        gate.deadLettered(PoisonGate.POISON.reference());

        assertThat(gate.tryAdmit()).isTrue();
    }

    @Test
    void anotherRecordsDeadLetterLeavesTheGateShut() {
        gate.tryAdmit();

        gate.deadLettered("PK-1");
        gate.deadLettered(null);

        assertThat(gate.tryAdmit()).isFalse();
    }

    /** A poison whose publish failed never reaches the consumer, so it must not shut the gate for good. */
    @Test
    void aPoisonThatNeverDeadLettersHoldsTheGateForThirtySeconds() {
        gate.tryAdmit();

        now.set(now.get().plus(Duration.ofSeconds(30)).minusMillis(1));
        assertThat(gate.tryAdmit()).isFalse();
        now.set(now.get().plusMillis(1));
        assertThat(gate.tryAdmit()).isTrue();
    }

    @Test
    void anUnpublishedPoisonSaysSoUntilTheHoldEnds() {
        gate.tryAdmit();
        gate.unpublished();

        assertThat(gate.heldByAnUnpublishedPoison()).isTrue();
        assertThat(gate.tryAdmit()).isFalse();

        now.set(now.get().plus(Duration.ofSeconds(30)));
        assertThat(gate.tryAdmit()).isTrue();
        assertThat(gate.heldByAnUnpublishedPoison()).isFalse();
    }

    @Test
    void aRetriedPoisonIsNotUnpublished() {
        gate.tryAdmit();

        assertThat(gate.heldByAnUnpublishedPoison()).isFalse();
    }
}
