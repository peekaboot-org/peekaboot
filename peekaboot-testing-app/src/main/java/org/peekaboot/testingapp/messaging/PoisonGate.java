package org.peekaboot.testingapp.messaging;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.peekaboot.testingapp.order.OrderedItem;

/**
 * Lets one poison order at a time onto the fulfilment consumer every visitor shares, so nobody can queue failures
 * faster than it works them off. A poison holds the gate until the consumer dead-letters it, or for {@link #HOLD}
 * should it never get there.
 */
public class PoisonGate {

    /** An order no row backs (no identity column yields id 0), so the listener fails on it. */
    public static final OrderPlaced POISON =
            new OrderPlaced(0, "PK-POISON", 1, List.of(new OrderedItem("WIDGET-1", 1)));

    /** Covers a publish that waits out the broker, so a poison lost on the way can't shut the gate for good. */
    private static final Duration HOLD = Duration.ofSeconds(30);

    private final InstantSource clock;

    private static final Hold RELEASED = new Hold(Instant.MIN, false);

    private final AtomicReference<Hold> hold = new AtomicReference<>(RELEASED);

    PoisonGate(InstantSource clock) {

        this.clock = clock;
    }

    /** Whether a poison may go out now; if it may, the gate holds until that poison is dead-lettered. */
    public boolean tryAdmit() {

        Instant now = clock.instant();
        Hold held = hold.get();
        return !now.isBefore(held.until()) && hold.compareAndSet(held, new Hold(now.plus(HOLD), false));
    }

    /** Marks the poison just admitted as one that never reached the broker, for the rest of its hold. */
    public void unpublished() {

        hold.updateAndGet(held -> new Hold(held.until(), true));
    }

    /** Whether the gate is shut by a poison that was never published, not by one the consumer is retrying. */
    public boolean heldByAnUnpublishedPoison() {

        Hold held = hold.get();
        return held.unpublished() && clock.instant().isBefore(held.until());
    }

    void deadLettered(@Nullable Object key) {

        if (POISON.reference().equals(key)) {
            hold.set(RELEASED);
        }
    }

    private record Hold(Instant until, boolean unpublished) {}
}
