package org.peekaboot.backend.systems;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.peekaboot.backend.domain.systems.Traffic;
import org.peekaboot.backend.systems.traffic.StoredTraffic;
import org.peekaboot.backend.systems.traffic.TrafficKey;
import org.peekaboot.backend.systems.traffic.TrafficNumbers;

/**
 * The numbers of one run's rows: the calls counted, and the stored traces holding them with the links that list
 * those.
 *
 * @param counted the calls of each kind of traffic: the counters' in the window, or for an ended run its stored
 *     traces' own
 */
record RunTraffic(Map<TrafficKey, TrafficNumbers> counted, StoredTraffic stored, TraceLinks links) {

    /** An ended run's numbers, which only its stored traces hold. */
    static RunTraffic ofStored(StoredTraffic stored, TraceLinks links) {
        Map<TrafficKey, TrafficNumbers> counted = new HashMap<>();
        stored.numbers().forEach((key, numbers) -> counted.put(key, numbers.numbers()));
        return new RunTraffic(counted, stored, links);
    }

    /** The systems a call went to or came from, counted or stored. */
    Set<SystemKey> systemsCalled() {
        Set<SystemKey> called = new HashSet<>();
        allKeys().forEach(key -> {
            if (key instanceof TrafficKey.Outgoing outgoing) {
                called.add(outgoing.system());
            } else if (key instanceof TrafficKey.Consumed consumed) {
                called.add(consumed.broker());
            }
        });
        return called;
    }

    /** Whether the calls counted or the stored traces hold such traffic. */
    boolean has(TrafficKey key) {
        return counted.containsKey(key) || stored.numbers().containsKey(key);
    }

    /** Every key of {@code type} the calls counted or the stored traces hold. */
    <K extends TrafficKey> Set<K> keys(Class<K> type) {
        Set<K> keys = new HashSet<>();
        allKeys().filter(type::isInstance).map(type::cast).forEach(keys::add);
        return keys;
    }

    Traffic of(TrafficKey key, TraceLinks.Links links) {
        TrafficNumbers numbers = counted.getOrDefault(key, TrafficNumbers.NONE);
        StoredTraffic.StoredNumbers storedNumbers = stored.numbers().get(key);
        return new Traffic(
                numbers.calls(),
                numbers.errors(),
                numbers.p95Ms(),
                storedNumbers == null ? 0 : storedNumbers.traces(),
                links.traces(),
                links.failedTraces());
    }

    private Stream<TrafficKey> allKeys() {
        return Stream.concat(counted.keySet().stream(), stored.numbers().keySet().stream());
    }
}
