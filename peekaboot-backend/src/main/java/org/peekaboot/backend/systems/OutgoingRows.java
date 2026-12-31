package org.peekaboot.backend.systems;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.systems.OutgoingSystem;
import org.peekaboot.backend.systems.SystemCall.Direction;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.traffic.TrafficKey;

/** Every system of one run's catalogue, in its order: by kind, then name. */
final class OutgoingRows {

    private OutgoingRows() {}

    /**
     * @param topics the topics each broker's messages went to or came from
     * @param calledThisRun the systems the running app has called, its counters and its stored traces together; null
     *     for an ended run, whose configuration is unknown, so no system of it is idle. Its catalogue spans every
     *     bucket of the store, so a system no listed trace called, which its numbers and link would show empty, is left
     *     out.
     */
    static List<OutgoingSystem> of(
            SystemCatalogue catalogue,
            RunTraffic traffic,
            Map<SystemKey, Set<Topic>> topics,
            @Nullable Set<SystemKey> calledThisRun) {
        return catalogue.entries().stream()
                .map(entry -> {
                    SystemKind kind = entry.key().kind();
                    boolean idle = calledThisRun != null
                            && entry.declared()
                            && kind.callsTraced()
                            && !calledThisRun.contains(entry.key());
                    return new OutgoingSystem(
                            entry.name(),
                            kind,
                            entry.namedFrom(),
                            entry.details(),
                            idle,
                            kind.callsTraced(),
                            topicsSent(topics.getOrDefault(entry.key(), Set.of())),
                            traffic.of(
                                    new TrafficKey.Outgoing(entry.key()),
                                    traffic.links().system(entry.name())));
                })
                .filter(system -> calledThisRun != null
                        || system.traffic().calls() > 0
                        || system.traffic().storedTraces() > 0)
                .toList();
    }

    private static List<String> topicsSent(Set<Topic> topics) {
        return topics.stream()
                .filter(topic -> topic.direction() == Direction.SEND)
                .map(Topic::name)
                .sorted()
                .toList();
    }
}
