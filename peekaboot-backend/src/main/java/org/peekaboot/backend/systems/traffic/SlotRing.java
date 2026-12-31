package org.peekaboot.backend.systems.traffic;

/**
 * Calls counted in time slots of one length, the newest {@code size} of them read as a window. A slot is made when
 * its first call arrives and replaced when the ring comes round to it again. Not thread-safe.
 */
final class SlotRing {

    private final long slotMillis;
    private final Slot[] slots;

    SlotRing(long slotMillis, int size) {
        this.slotMillis = slotMillis;
        this.slots = new Slot[size];
    }

    static SlotRing of(TrafficWindow window) {
        return new SlotRing(window.slotMillis(), window.slots());
    }

    void add(long atMillis, boolean failed, long durationMs) {
        long index = Math.floorDiv(atMillis, slotMillis);
        int position = positionOf(index);
        Slot slot = slots[position];
        if (slot != null && slot.index > index) {
            return;
        }
        if (slot == null || slot.index < index) {
            slot = new Slot(index);
            slots[position] = slot;
        }
        slot.calls++;
        if (failed) {
            slot.errors++;
        }
        slot.durations.record(durationMs);
    }

    /** Takes back one {@link #add} with the same arguments, unless the ring has reused its slot since. */
    void remove(long atMillis, boolean failed, long durationMs) {
        long index = Math.floorDiv(atMillis, slotMillis);
        Slot slot = slots[positionOf(index)];
        if (slot == null || slot.index != index || slot.calls == 0) {
            return;
        }
        slot.calls--;
        if (failed) {
            slot.errors--;
        }
        slot.durations.remove(durationMs);
    }

    /** The slots of the window that ends with the one holding {@code nowMillis}. */
    TrafficNumbers read(long nowMillis) {
        long newest = Math.floorDiv(nowMillis, slotMillis);
        long calls = 0;
        long errors = 0;
        DurationHistogram durations = new DurationHistogram();
        for (Slot slot : slots) {
            if (slot != null && slot.index > newest - slots.length && slot.index <= newest) {
                calls += slot.calls;
                errors += slot.errors;
                durations.add(slot.durations);
            }
        }
        return new TrafficNumbers(calls, errors, durations.p95Ms());
    }

    private int positionOf(long index) {
        return (int) Math.floorMod(index, (long) slots.length);
    }

    private static final class Slot {

        private final long index;
        private final DurationHistogram durations = new DurationHistogram();
        private long calls;
        private long errors;

        private Slot(long index) {
            this.index = index;
        }
    }
}
