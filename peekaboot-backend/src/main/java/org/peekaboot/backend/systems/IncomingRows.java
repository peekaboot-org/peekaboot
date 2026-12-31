package org.peekaboot.backend.systems;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.systems.BrokerEntry;
import org.peekaboot.backend.domain.systems.HttpApiEntry;
import org.peekaboot.backend.domain.systems.Incoming;
import org.peekaboot.backend.domain.systems.RouteEntry;
import org.peekaboot.backend.domain.systems.ScheduledEntry;
import org.peekaboot.backend.systems.SystemCall.Direction;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.callers.Callers;
import org.peekaboot.backend.systems.traffic.TrafficKey;

/** The ways traffic came into the app in one run, each listed where its calls were counted or stored. */
final class IncomingRows {

    static final int TOP_ROUTES = 5;

    private static final TrafficKey.HttpApi HTTP_API = new TrafficKey.HttpApi();
    private static final TrafficKey.Scheduled SCHEDULED = new TrafficKey.Scheduled();

    private static final Comparator<RouteEntry> BUSIEST_FIRST = Comparator.comparingLong(
                    (RouteEntry route) -> route.traffic().calls())
            .thenComparingInt(route -> route.traffic().storedTraces())
            .reversed()
            .thenComparing(RouteEntry::route)
            .thenComparing(RouteEntry::method);

    private IncomingRows() {}

    /**
     * @param topics the topics each broker's messages went to or came from
     * @param callers who sent the requests
     */
    static Incoming of(
            RunTraffic traffic, SystemCatalogue catalogue, Map<SystemKey, Set<Topic>> topics, Callers callers) {
        return new Incoming(httpApi(traffic, callers), brokers(traffic, catalogue, topics), scheduled(traffic));
    }

    private static @Nullable HttpApiEntry httpApi(RunTraffic traffic, Callers callers) {
        if (!traffic.has(HTTP_API)) {
            return null;
        }
        List<RouteEntry> routes = traffic.keys(TrafficKey.Route.class).stream()
                .map(route -> new RouteEntry(
                        route.method(),
                        route.route(),
                        traffic.of(route, traffic.links().route(route.route()))))
                .sorted(BUSIEST_FIRST)
                .toList();
        return new HttpApiEntry(
                traffic.of(HTTP_API, traffic.links().httpApi()),
                routes.size(),
                routes.subList(0, Math.min(routes.size(), TOP_ROUTES)),
                callers);
    }

    /** A broker the catalogue cannot name has no name a link could carry. */
    private static List<BrokerEntry> brokers(
            RunTraffic traffic, SystemCatalogue catalogue, Map<SystemKey, Set<Topic>> topics) {
        return traffic.keys(TrafficKey.Consumed.class).stream()
                .map(consumed -> {
                    String name = catalogue.nameOf(consumed.broker());
                    return name == null
                            ? null
                            : new BrokerEntry(
                                    name,
                                    topicsReceived(topics.getOrDefault(consumed.broker(), Set.of())),
                                    traffic.of(consumed, traffic.links().consumedFrom(name)));
                })
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(BrokerEntry::system))
                .toList();
    }

    private static List<String> topicsReceived(Set<Topic> topics) {
        return topics.stream()
                .filter(topic -> topic.direction() == Direction.RECEIVE)
                .map(Topic::name)
                .sorted()
                .toList();
    }

    private static @Nullable ScheduledEntry scheduled(RunTraffic traffic) {
        return traffic.has(SCHEDULED)
                ? new ScheduledEntry(traffic.of(SCHEDULED, traffic.links().scheduled()))
                : null;
    }
}
