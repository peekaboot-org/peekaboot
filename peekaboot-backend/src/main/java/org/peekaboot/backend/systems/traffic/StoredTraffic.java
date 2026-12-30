package org.peekaboot.backend.systems.traffic;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;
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

/**
 * The traffic stored traces hold, classified as the live counters classify it. Calls are spans and count once each.
 * Traces are the listing's rows, judged as the listing's filters judge them, so a row count equals what its link
 * lists: a trace whose call sits in an async task lists twice, as itself and as the task's row.
 *
 * @param topics the topics each broker's stored messages went to or came from
 */
public record StoredTraffic(Map<TrafficKey, StoredNumbers> numbers, Map<SystemKey, Set<Topic>> topics) {

    /**
     * One kind of stored traffic: its calls, and the rows that hold them.
     *
     * @param traces the rows holding such a call. For a call to a system, a row holding a call to it either way
     *     within the row's spans, as the system filter finds it. For consumed messages, such a row whose root is a
     *     message consumer, as the consumed link adds that root filter. For incoming traffic, a row whose own root
     *     is such a request or run, as the root and request filters read it
     * @param failedTraces the rows holding a failed one, judged the same way
     */
    public record StoredNumbers(TrafficNumbers numbers, int traces, int failedTraces) {}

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
        private final Map<SystemKey, int[]> rowsCalling = new HashMap<>();
        private final Map<SystemKey, int[]> consumerRowsCalling = new HashMap<>();
        private final Map<TrafficKey, int[]> rowsRooted = new HashMap<>();

        private Tally(SystemConfiguration config, SpanSystems spans) {
            this.config = config;
            this.spans = spans;
        }

        private void count(TraceDataBundle bundle) {
            RowCalls wholeTrace = new RowCalls();
            forEachSpan(bundle, null, (span, asyncEntry) -> {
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
                RowCalls rowCalls = row.subtree() ? callsWithin(bundle, row.subtreeRootSpanId()) : wholeTrace;
                rowCalls.systems.forEach((system, failed) -> tick(rowsCalling, system, failed));
                SpanData rowRoot = row.rootSpan();
                if (RootActionTypes.of(rowRoot) == RootActionType.MESSAGE_CONSUMER) {
                    rowCalls.systems.forEach((system, failed) -> tick(consumerRowsCalling, system, failed));
                }
                if (rowRoot != null) {
                    countRoot(rowRoot);
                }
            }
        }

        private RowCalls callsWithin(TraceDataBundle bundle, @Nullable String subtreeRootSpanId) {
            RowCalls rowCalls = new RowCalls();
            forEachSpan(
                    bundle,
                    subtreeRootSpanId,
                    (span, asyncEntry) ->
                            TrafficEntries.of(span, asyncEntry, config, spans).forEach(rowCalls::add));
            return rowCalls;
        }

        /** Incoming entries come only from a span that is no call, so the root's async status changes nothing. */
        private void countRoot(SpanData root) {
            for (TrafficEntries.Classified entry : TrafficEntries.of(root, false, config, spans)) {
                if (entry.call() == null) {
                    tick(rowsRooted, entry.key(), entry.failed());
                }
            }
        }

        private static <K> void tick(Map<K, int[]> rows, K key, boolean failed) {
            int[] counts = rows.computeIfAbsent(key, ignored -> new int[2]);
            counts[0]++;
            if (failed) {
                counts[1]++;
            }
        }

        private StoredTraffic result() {
            Map<TrafficKey, StoredNumbers> numbers = new LinkedHashMap<>();
            calls.forEach((key, ring) -> {
                int[] rows =
                        switch (key) {
                            case TrafficKey.Outgoing outgoing -> rowsCalling.get(outgoing.system());
                            case TrafficKey.Consumed consumed -> consumerRowsCalling.get(consumed.broker());
                            case TrafficKey.HttpApi api -> rowsRooted.get(api);
                            case TrafficKey.Route route -> rowsRooted.get(route);
                            case TrafficKey.Scheduled scheduled -> rowsRooted.get(scheduled);
                        };
                numbers.put(
                        key, new StoredNumbers(ring.read(0), rows == null ? 0 : rows[0], rows == null ? 0 : rows[1]));
            });
            Map<SystemKey, Set<Topic>> namedTopics = new HashMap<>();
            topics.forEach((broker, named) -> namedTopics.put(broker, Set.copyOf(named)));
            return new StoredTraffic(numbers, namedTopics);
        }

        /** {@link TraceDataBundle#anySpan} visits every span of the row when the test never holds. */
        private static void forEachSpan(
                TraceDataBundle bundle, @Nullable String subtreeRootSpanId, BiConsumer<SpanData, Boolean> visit) {
            bundle.anySpan(subtreeRootSpanId, (span, asyncEntry) -> {
                visit.accept(span, asyncEntry);
                return false;
            });
        }
    }

    /** The systems one row calls either way, each with whether a call to it failed. */
    private static final class RowCalls {

        private final Map<SystemKey, Boolean> systems = new HashMap<>();

        private void add(TrafficEntries.Classified entry) {
            SystemCall call = entry.call();
            if (call != null) {
                systems.merge(call.key(), entry.failed(), Boolean::logicalOr);
            }
        }
    }
}
