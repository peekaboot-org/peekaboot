package org.peekaboot.backend.systems.traffic;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.peekaboot.backend.systems.SystemKey;

/**
 * The run's calls per kind of traffic in every window, and what each trace counted while a discard can still take it
 * back. A trace stays open from its first counted call or named system until it is closed, or until more than
 * {@code undoCapacity} calls and namings are open and it is the oldest. Reading never takes this object's lock.
 * {@link LiveTraffic} holds it to name a system and count the call as one step against a discard.
 */
final class TrafficCounters {

    private final int undoCapacity;
    private final Map<TrafficKey, Counter> counters = new ConcurrentHashMap<>();
    private final Map<String, OpenTrace> openTraces = new LinkedHashMap<>();
    /** The open traces that named each system no closed trace has named yet. */
    private final Map<SystemKey, Set<String>> unconfirmed = new HashMap<>();

    private int openEntries;

    TrafficCounters(int undoCapacity) {
        this.undoCapacity = undoCapacity;
    }

    synchronized void count(String traceId, List<TrafficEntries.Classified> entries, long at) {
        for (TrafficEntries.Classified entry : entries) {
            Counter counter = counters.computeIfAbsent(entry.key(), key -> new Counter());
            counter.add(at, entry.failed(), entry.durationMs());
            open(traceId).calls.add(new CountedCall(counter, at, entry.failed(), entry.durationMs()));
            openEntries++;
        }
        keepWithinCapacity();
    }

    /** A system the trace named; one that only discarded traces named is forgotten with the last of them. */
    synchronized void named(String traceId, SystemKey system, boolean first) {
        Set<String> namers =
                first ? unconfirmed.computeIfAbsent(system, key -> new HashSet<>()) : unconfirmed.get(system);
        if (namers != null && namers.add(traceId)) {
            open(traceId).named.add(system);
            openEntries++;
            keepWithinCapacity();
        }
    }

    /** Nothing the trace counted can be taken back from now on, and every system it named stays. */
    synchronized void close(String traceId) {
        OpenTrace open = openTraces.remove(traceId);
        if (open != null) {
            openEntries -= open.entries();
            open.named.forEach(unconfirmed::remove);
        }
    }

    /** Takes back every call the trace counted and hands each system only discarded traces named to {@code forget}. */
    synchronized void discard(String traceId, Consumer<SystemKey> forget) {
        OpenTrace open = openTraces.remove(traceId);
        if (open == null) {
            return;
        }
        openEntries -= open.entries();
        open.calls.forEach(CountedCall::takeBack);
        open.named.forEach(system -> {
            Set<String> namers = unconfirmed.get(system);
            if (namers != null && namers.remove(traceId) && namers.isEmpty()) {
                unconfirmed.remove(system);
                forget.accept(system);
            }
        });
    }

    private void keepWithinCapacity() {
        while (openEntries > undoCapacity) {
            close(openTraces.keySet().iterator().next());
        }
    }

    /** Each kind of traffic with a call in {@code window}. */
    Map<TrafficKey, TrafficNumbers> numbers(TrafficWindow window, long now) {
        Map<TrafficKey, TrafficNumbers> numbers = new LinkedHashMap<>();
        counters.forEach((key, counter) -> {
            TrafficNumbers read = counter.read(window, now);
            if (read.calls() > 0) {
                numbers.put(key, read);
            }
        });
        return numbers;
    }

    private OpenTrace open(String traceId) {
        return openTraces.computeIfAbsent(traceId, id -> new OpenTrace());
    }

    private record CountedCall(Counter counter, long at, boolean failed, long durationMs) {

        void takeBack() {
            counter.remove(at, failed, durationMs);
        }
    }

    private static final class OpenTrace {

        private final List<CountedCall> calls = new ArrayList<>();
        private final List<SystemKey> named = new ArrayList<>();

        private int entries() {
            return calls.size() + named.size();
        }
    }

    /** One kind of traffic in every window, behind one lock. */
    private static final class Counter {

        private final Map<TrafficWindow, SlotRing> rings = new EnumMap<>(TrafficWindow.class);

        private Counter() {
            for (TrafficWindow window : TrafficWindow.values()) {
                rings.put(window, SlotRing.of(window));
            }
        }

        synchronized void add(long at, boolean failed, long durationMs) {
            rings.values().forEach(ring -> ring.add(at, failed, durationMs));
        }

        /** Takes back one {@link #add} with the same arguments, in every window whose slot still holds it. */
        synchronized void remove(long at, boolean failed, long durationMs) {
            rings.values().forEach(ring -> ring.remove(at, failed, durationMs));
        }

        synchronized TrafficNumbers read(TrafficWindow window, long now) {
            return rings.get(window).read(now);
        }
    }
}
