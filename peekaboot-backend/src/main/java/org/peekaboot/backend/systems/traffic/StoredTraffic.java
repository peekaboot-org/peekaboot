package org.peekaboot.backend.systems.traffic;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.peekaboot.backend.analysis.RootActionTypes;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCall;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.SystemConfiguration;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.ListingRoots;
import org.peekaboot.backend.tracing.store.TraceDataBundle;
import org.peekaboot.backend.tracing.tags.HttpSpanTags;

/**
 * The traffic stored traces hold, classified as the live counters classify it. Calls are spans and count once each.
 * Traces are the listing's rows, judged as the listing's filters judge them, so a row count equals what its link
 * lists: a trace whose call sits in an async task lists twice, as itself and as the task's row.
 *
 * @param numbers each kind of traffic a stored call counts toward, and the outgoing traffic of a broker the app only
 *     received from, with no calls but the rows that received
 * @param topics the topics each broker's stored messages went to or came from
 */
public record StoredTraffic(Map<TrafficKey, StoredNumbers> numbers, Map<SystemKey, Set<Topic>> topics) {

    /**
     * One kind of stored traffic: its calls, and the rows that hold them.
     *
     * @param traces the rows holding such a call, an upkeep row never, as the listing hides those by default. For a
     *     call to a system, a row holding a call to it either way
     *     within the row's spans, as the system filter finds it. For consumed messages, a row holding a consumer span
     *     of the broker, as the consumed filter finds it. For a route, a trace's row answered on that
     *     route whatever its method, as the route filter reads it. For other incoming traffic, a row whose own root
     *     is such a request or run, as the root filter reads it
     */
    public record StoredNumbers(TrafficNumbers numbers, int traces) {}

    public static StoredTraffic of(List<TraceDataBundle> bundles, SystemConfiguration config, SpanSystems spans) {
        Tally tally = new Tally(config, spans);
        bundles.forEach(tally::count);
        return tally.result();
    }

    private static final class Tally {

        private final SystemConfiguration config;
        private final SpanSystems spans;
        private final Map<TrafficKey, SlotRing> calls = new LinkedHashMap<>();
        private final Map<SystemKey, Set<Topic>> topics = new HashMap<>();
        private final Map<SystemKey, Integer> rowsCalling = new HashMap<>();
        private final Map<SystemKey, Integer> consumerRowsCalling = new HashMap<>();
        private final Map<TrafficKey, Integer> rowsRooted = new HashMap<>();
        private final Map<String, Integer> rowsOnRoute = new HashMap<>();

        private Tally(SystemConfiguration config, SpanSystems spans) {
            this.config = config;
            this.spans = spans;
        }

        private void count(TraceDataBundle bundle) {
            RowCalls wholeTrace = new RowCalls();
            bundle.forEachSpan(null, (span, asyncEntry) -> {
                for (TrafficEntries.Classified entry : TrafficEntries.of(span, asyncEntry, config, spans)) {
                    calls.computeIfAbsent(entry.key(), key -> SlotRing.of(TrafficWindow.RUN))
                            .add(0, entry.failed(), entry.durationMs());
                    SystemCall call = entry.call();
                    Topic topic = call == null ? null : call.topic();
                    if (call != null && topic != null) {
                        topics.computeIfAbsent(call.key(), broker -> new HashSet<>())
                                .add(topic);
                    }
                    wholeTrace.add(entry);
                }
            });
            for (ListingRoots.Row row : bundle.listingRoots().rows()) {
                countRow(bundle, row, wholeTrace);
            }
        }

        /** @param wholeTrace the calls of the whole trace, which its own row holds */
        private void countRow(TraceDataBundle bundle, ListingRoots.Row row, RowCalls wholeTrace) {
            SpanData rowRoot = row.rootSpan();
            RootActionType rootType = RootActionTypes.of(rowRoot);
            // the listing hides upkeep rows unless asked for every type, and no link asks
            if (rootType == RootActionType.MAINTENANCE) {
                return;
            }
            RowCalls rowCalls =
                    row.subtree() ? RowCalls.within(bundle, row.subtreeRootSpanId(), config, spans) : wholeTrace;
            rowCalls.forEachSystem(system -> tick(rowsCalling, system));
            rowCalls.forEachConsumedBroker(broker -> tick(consumerRowsCalling, broker));
            if (rowRoot != null) {
                countRoot(rowRoot);
                if (!row.subtree()) {
                    countRoute(rowRoot);
                }
            }
        }

        /** Incoming entries come only from a span that is no call, so the root's async status changes nothing. */
        private void countRoot(SpanData root) {
            for (TrafficEntries.Classified entry : TrafficEntries.of(root, false, config, spans)) {
                if (entry.call() == null) {
                    tick(rowsRooted, entry.key());
                }
            }
        }

        /** Only a trace's own row answered a request, so only it carries the route the filter reads. */
        private void countRoute(SpanData root) {
            String route = root.tags() == null ? null : HttpSpanTags.route(root.tags());
            if (route != null) {
                tick(rowsOnRoute, route);
            }
        }

        private static <K> void tick(Map<K, Integer> rows, K key) {
            rows.merge(key, 1, Integer::sum);
        }

        private StoredTraffic result() {
            Map<TrafficKey, StoredNumbers> numbers = new LinkedHashMap<>();
            calls.forEach((key, ring) -> {
                Integer rows =
                        switch (key) {
                            case TrafficKey.Outgoing outgoing -> rowsCalling.get(outgoing.system());
                            case TrafficKey.Consumed consumed -> consumerRowsCalling.get(consumed.broker());
                            case TrafficKey.HttpApi api -> rowsRooted.get(api);
                            case TrafficKey.Route route -> rowsOnRoute.get(route.route());
                            case TrafficKey.Scheduled scheduled -> rowsRooted.get(scheduled);
                        };
                numbers.put(key, new StoredNumbers(ring.read(0), rows == null ? 0 : rows));
            });
            // a broker the app only received from: the system filter lists those rows all the same
            rowsCalling.forEach((system, rows) ->
                    numbers.putIfAbsent(new TrafficKey.Outgoing(system), new StoredNumbers(TrafficNumbers.NONE, rows)));
            Map<SystemKey, Set<Topic>> namedTopics = new HashMap<>();
            topics.forEach((broker, named) -> namedTopics.put(broker, Set.copyOf(named)));
            return new StoredTraffic(numbers, namedTopics);
        }
    }
}
