package org.peekaboot.backend.systems.traffic;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SlotRingTest {

    private static final long SECOND = 1000;

    /** Starts a slot, so the window's edge falls on a slot's edge. */
    private static final long T0 = 1_000_000 * SECOND;

    @Test
    void aReadSumsCallsErrorsAndDurations() {
        SlotRing ring = new SlotRing(10 * SECOND, 3);
        ring.add(T0, false, 10);
        ring.add(T0 + 10 * SECOND, true, 40);

        assertThat(ring.read(T0 + 20 * SECOND)).isEqualTo(new TrafficNumbers(2, 1, 40L));
    }

    @Test
    void aSlotLeavesTheReadOnceTheRingHasMovedPastIt() {
        SlotRing ring = new SlotRing(10 * SECOND, 3);
        ring.add(T0, false, 10);

        assertThat(ring.read(T0 + 29 * SECOND).calls()).isEqualTo(1);
        assertThat(ring.read(T0 + 30 * SECOND).calls()).isZero();
    }

    /** {@code T0 + 30 s} falls on {@code T0}'s slot again: what that slot held belongs to a slot long gone. */
    @Test
    void aSlotReusedByTheRingStartsEmpty() {
        SlotRing ring = new SlotRing(10 * SECOND, 3);
        ring.add(T0, true, 10);

        ring.add(T0 + 30 * SECOND, false, 20);

        assertThat(ring.read(T0 + 30 * SECOND)).isEqualTo(new TrafficNumbers(1, 0, 20L));
    }

    /** A late arrival must not wipe the newer slot that took its place. */
    @Test
    void aCallOlderThanItsReusedSlotIsDropped() {
        SlotRing ring = new SlotRing(10 * SECOND, 3);
        ring.add(T0 + 30 * SECOND, false, 20);

        ring.add(T0, true, 10);

        assertThat(ring.read(T0 + 30 * SECOND)).isEqualTo(new TrafficNumbers(1, 0, 20L));
    }

    @Test
    void aRingWithoutCallsReadsNone() {
        assertThat(new SlotRing(10 * SECOND, 3).read(T0)).isEqualTo(new TrafficNumbers(0, 0, null));
    }

    @Test
    void theRunWindowNeverForgets() {
        SlotRing ring = SlotRing.of(TrafficWindow.RUN);
        ring.add(T0, false, 10);

        assertThat(ring.read(T0 + 400L * 24 * 60 * 60 * SECOND).calls()).isEqualTo(1);
    }
}
