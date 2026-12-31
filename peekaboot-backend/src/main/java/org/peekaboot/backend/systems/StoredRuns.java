package org.peekaboot.backend.systems;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.systems.callers.CallerAddress;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.peekaboot.backend.tracing.store.ListedTrace;
import org.peekaboot.backend.tracing.store.TraceBucket;
import org.peekaboot.backend.tracing.store.TraceDataBundle;
import org.peekaboot.backend.tracing.store.TraceStore;

/**
 * The runs the stored traces belong to, read from the All bucket, which the trace listing lists by default: a count
 * taken here is what a link into the listing lists.
 *
 * @param current the start of the running app's run, null before it reported ready or without a store
 * @param listed the All bucket's traces, newest first
 */
record StoredRuns(@Nullable Instant current, List<TraceDataBundle> listed) {

    StoredRuns {
        listed = List.copyOf(listed);
    }

    static StoredRuns of(@Nullable TraceStore store) {
        if (store == null) {
            return new StoredRuns(null, List.of());
        }
        return new StoredRuns(
                store.currentRunStart(),
                store.getTraces(TraceBucket.ALL, Integer.MAX_VALUE).stream()
                        .map(ListedTrace::bundle)
                        .toList());
    }

    /** The running app's start where known, then each ended run's, newest first. */
    List<Instant> runs() {
        return Stream.concat(
                        Stream.ofNullable(current),
                        listed.stream()
                                .filter(TraceDataBundle::runEnded)
                                .map(TraceDataBundle::runStart)
                                .filter(Objects::nonNull)
                                .distinct()
                                .sorted(Comparator.reverseOrder()))
                .toList();
    }

    List<TraceDataBundle> ofRunningApp() {
        return listed.stream().filter(bundle -> !bundle.runEnded()).toList();
    }

    List<TraceDataBundle> ofEndedRun(Instant run) {
        return listed.stream()
                .filter(bundle -> bundle.runEnded() && run.equals(bundle.runStart()))
                .toList();
    }

    /** The calls of each caller, one per stored request, as the counters count them for the running app. */
    static Map<CallerAddress, Long> callers(List<TraceDataBundle> traces) {
        Map<CallerAddress, Long> calls = new HashMap<>();
        for (TraceDataBundle trace : traces) {
            RequestCompletedEvent request = trace.request();
            if (request != null) {
                calls.merge(CallerAddress.of(request), 1L, Long::sum);
            }
        }
        return calls;
    }
}
