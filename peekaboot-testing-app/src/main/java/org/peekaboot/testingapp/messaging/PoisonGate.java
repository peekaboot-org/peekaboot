package org.peekaboot.testingapp.messaging;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/**
 * Lets one poison order at a time onto the fulfilment consumer every visitor shares, so nobody can queue failures
 * faster than it works them off. A poison holds the gate until the consumer dead-letters it, or for {@link #HOLD}
 * should it never get there.
 */
public class PoisonGate {

    /** An order no row backs (no identity column yields id 0), so the listener fails on it. */
    public static final OrderPlaced POISON = new OrderPlaced(0, "PK-POISON", 1, "WIDGET-1", 1);

    /** Covers a publish that waits out the broker, so a poison lost on the way can't shut the gate for good. */
    private static final Duration HOLD = Duration.ofSeconds(30);

    private final InstantSource clock;

    private final AtomicReference<Instant> heldUntil = new AtomicReference<>(Instant.MIN);

    PoisonGate(InstantSource clock) {

        this.clock = clock;
    }

    /** Whether a poison may go out now; if it may, the gate holds until that poison is dead-lettered. */
    public boolean tryAdmit() {

        Instant now = clock.instant();
        Instant held = heldUntil.get();
        return !now.isBefore(held) && heldUntil.compareAndSet(held, now.plus(HOLD));
    }

    void deadLettered(@Nullable Object key) {

        if (POISON.reference().equals(key)) {
            heldUntil.set(Instant.MIN);
        }
    }
}
