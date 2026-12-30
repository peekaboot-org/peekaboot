package org.peekaboot.backend.systems.traffic;

import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.peekaboot.backend.analysis.CallTypes;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCall;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.SystemConfiguration;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TrafficFeed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Counts every call of the current run as its span finishes, in each {@link TrafficWindow}, and keeps every system
 * the run's spans named. A restart begins with nothing: restored traces never reach a feed.
 *
 * <p>A span that finishes before {@link #markReady()} is held, since classifying it needs the configuration, which
 * is read from beans only once the app is ready. Held spans are counted in the slot they finished in. Beyond
 * {@link #STARTUP_CAPACITY} a span is dropped and counted, and the ready event says how many.
 */
public final class LiveTraffic implements TrafficFeed {

    /** Startup work such as migrations finishes a few hundred spans; this keeps an app that never gets ready bounded. */
    static final int STARTUP_CAPACITY = 10_000;

    private static final Logger log = LoggerFactory.getLogger(LiveTraffic.class);

    private final Clock clock;
    private final SpanSystems spans;
    private final DeclaredSystems declared;

    private final Map<TrafficKey, Counter> counters = new ConcurrentHashMap<>();
    private final Map<SystemKey, SystemDetails> seen = new ConcurrentHashMap<>();
    private final Map<SystemKey, Set<Topic>> topics = new ConcurrentHashMap<>();

    private final Object startupLock = new Object();
    private List<FinishedSpan> held = new ArrayList<>();
    private int dropped;
    private volatile boolean counting;

    public LiveTraffic(Clock clock, SpanSystems spans, DeclaredSystems declared) {
        this.clock = clock;
        this.spans = spans;
        this.declared = declared;
    }

    @Override
    public void spanFinished(SpanData span) {
        if (SpanSystems.isUpkeep(span)) {
            return;
        }
        long finishedAt = clock.millis();
        if (!counting) {
            synchronized (startupLock) {
                if (!counting) {
                    if (held.size() < STARTUP_CAPACITY) {
                        held.add(new FinishedSpan(span, finishedAt));
                    } else {
                        dropped++;
                    }
                    return;
                }
            }
        }
        count(span, finishedAt);
    }

    @Override
    public void requestCompleted(RequestCompletedEvent request) {
        // the callers a request names are not counted yet
    }

    /**
     * Marks the declared systems ready and reads their configuration here, so no exporting thread pays for the first
     * read and the held spans are classified with it. Then counts the held spans, including any that finish
     * meanwhile, and from then on counts each span as it finishes. Counting a held span never fails the ready event:
     * one that throws is skipped and reported.
     */
    public void markReady() {
        declared.markReady();
        declared.current();
        int failed = 0;
        RuntimeException firstFailure = null;
        int droppedBeforeReady;
        while (true) {
            List<FinishedSpan> batch;
            synchronized (startupLock) {
                if (held.isEmpty()) {
                    counting = true;
                    droppedBeforeReady = dropped;
                    dropped = 0;
                    break;
                }
                batch = held;
                held = new ArrayList<>();
            }
            for (FinishedSpan finished : batch) {
                try {
                    count(finished.span(), finished.at());
                } catch (RuntimeException failure) {
                    failed++;
                    firstFailure = firstFailure == null ? failure : firstFailure;
                }
            }
        }
        if (droppedBeforeReady > 0) {
            log.warn(
                    "Peekaboot systems: {} spans finished before the app was ready, past the {} kept, and are not"
                            + " counted",
                    droppedBeforeReady,
                    STARTUP_CAPACITY);
        }
        if (firstFailure != null) {
            log.warn(
                    "Peekaboot systems: could not count {} spans that finished before the app was ready ({})",
                    failed,
                    firstFailure.toString());
        }
    }

    /** Each kind of traffic with a call in {@code window}. */
    public Map<TrafficKey, TrafficNumbers> numbers(TrafficWindow window) {
        long now = clock.millis();
        Map<TrafficKey, TrafficNumbers> numbers = new LinkedHashMap<>();
        counters.forEach((key, counter) -> {
            TrafficNumbers read = counter.read(window, now);
            if (read.calls() > 0) {
                numbers.put(key, read);
            }
        });
        return numbers;
    }

    /** The route patterns requests were answered on in {@code window}, whatever their method. */
    public Set<String> routesIn(TrafficWindow window) {
        Set<String> routes = new HashSet<>();
        numbers(window).keySet().forEach(key -> {
            if (key instanceof TrafficKey.Route route) {
                routes.add(route.route());
            }
        });
        return routes;
    }

    /** Every system a span of this run named, a span that was no call included, with what the spans said of it. */
    public Map<SystemKey, SystemDetails> seen() {
        return Map.copyOf(seen);
    }

    /** The topics this run sent to or received from, by broker. */
    public Map<SystemKey, Set<Topic>> topics() {
        Map<SystemKey, Set<Topic>> copy = new HashMap<>();
        topics.forEach((broker, named) -> copy.put(broker, Set.copyOf(named)));
        return copy;
    }

    /**
     * A single span's async-entry status is unknown here. It only turns app code into background work, neither of
     * which is a call, and a scheduled run is told by its tags.
     */
    private void count(SpanData span, long finishedAt) {
        SystemConfiguration configuration = declared.current();
        CallType type = CallTypes.of(span, false);
        SystemCall call = spans.of(span, type, configuration);
        if (call != null) {
            seen.merge(call.key(), call.seen(), SystemDetails::orElse);
            Topic topic = call.topic();
            if (topic != null) {
                topics.computeIfAbsent(call.key(), broker -> ConcurrentHashMap.newKeySet())
                        .add(topic);
            }
        }
        for (TrafficEntries.Classified entry : TrafficEntries.of(span, type, call)) {
            counters.computeIfAbsent(entry.key(), key -> new Counter())
                    .add(finishedAt, entry.failed(), entry.durationMs());
        }
    }

    private record FinishedSpan(SpanData span, long at) {}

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

        synchronized TrafficNumbers read(TrafficWindow window, long now) {
            return rings.get(window).read(now);
        }
    }
}
