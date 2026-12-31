package org.peekaboot.backend.systems.callers;

import java.time.Clock;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import org.peekaboot.backend.systems.traffic.TrafficWindow;

/** Counts the calls of each caller in every {@link TrafficWindow}. */
public final class CallerTraffic {

    /** Bounds a slot on a busy public app; calls past it are counted without an address. */
    static final int CALLERS_PER_SLOT = 256;

    private final Clock clock;
    private final Map<TrafficWindow, Ring> rings = new EnumMap<>(TrafficWindow.class);

    public CallerTraffic(Clock clock) {
        this.clock = clock;
        for (TrafficWindow window : TrafficWindow.values()) {
            rings.put(window, new Ring(window));
        }
    }

    public synchronized void record(CallerAddress caller) {
        long now = clock.millis();
        rings.values().forEach(ring -> ring.add(now, caller));
    }

    /** The calls of each caller in {@code window}; calls past the callers a slot keeps are under one made-up caller. */
    public synchronized Map<CallerAddress, Long> calls(TrafficWindow window) {
        return rings.get(window).read(clock.millis());
    }

    private static final class Ring {

        private final long slotMillis;
        private final Slot[] slots;

        private Ring(TrafficWindow window) {
            this.slotMillis = window.slotMillis();
            this.slots = new Slot[window.slots()];
        }

        void add(long atMillis, CallerAddress caller) {
            long index = Math.floorDiv(atMillis, slotMillis);
            int position = (int) Math.floorMod(index, (long) slots.length);
            Slot slot = slots[position];
            if (slot != null && slot.index > index) {
                return;
            }
            if (slot == null || slot.index < index) {
                slot = new Slot(index);
                slots[position] = slot;
            }
            slot.add(caller);
        }

        Map<CallerAddress, Long> read(long nowMillis) {
            long newest = Math.floorDiv(nowMillis, slotMillis);
            Map<CallerAddress, Long> calls = new HashMap<>();
            for (Slot slot : slots) {
                if (slot != null && slot.index > newest - slots.length && slot.index <= newest) {
                    slot.calls.forEach((caller, count) -> calls.merge(caller, count, Long::sum));
                }
            }
            return calls;
        }
    }

    private static final class Slot {

        private final long index;
        private final Map<CallerAddress, Long> calls = new HashMap<>();

        private Slot(long index) {
            this.index = index;
        }

        void add(CallerAddress caller) {
            CallerAddress counted =
                    calls.containsKey(caller) || calls.size() < CALLERS_PER_SLOT ? caller : CallerAddress.UNTRACKED;
            calls.merge(counted, 1L, Long::sum);
        }
    }
}
