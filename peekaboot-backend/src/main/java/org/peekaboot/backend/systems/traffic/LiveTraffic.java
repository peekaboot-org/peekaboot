package org.peekaboot.backend.systems.traffic;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.peekaboot.backend.analysis.CallTypes;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCall;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.SystemConfiguration;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.systems.callers.CallerAddress;
import org.peekaboot.backend.systems.callers.CallerTraffic;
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
 *
 * <p>An excluded request, such as a health probe, is discarded by its root span, which finishes after the calls it
 * made were counted. So what a trace counted stays open to {@link #traceDiscarded} until a local root of it arrives,
 * which means the request was kept, or until {@link #UNDO_CAPACITY} calls and namings of younger traces push it
 * out.
 */
public final class LiveTraffic implements TrafficFeed {

    /** Startup work such as migrations finishes a few hundred spans; this keeps an app that never gets ready bounded. */
    static final int STARTUP_CAPACITY = 10_000;

    /** Systems a run keeps; an app calling a host per tenant would otherwise grow without end. */
    static final int MAX_SYSTEMS = 256;

    static final int MAX_TOPICS_PER_BROKER = 100;

    /** Calls and namings open to a discard; a trace whose local root never arrives would stay open forever. */
    static final int UNDO_CAPACITY = 10_000;

    private static final Logger log = LoggerFactory.getLogger(LiveTraffic.class);

    private final Clock clock;
    private final SpanSystems spans;
    private final DeclaredSystems declared;
    private final CallerTraffic callerTraffic;

    private final TrafficCounters counters = new TrafficCounters(UNDO_CAPACITY);
    private final Map<SystemKey, SystemDetails> seen = new ConcurrentHashMap<>();
    private final Map<SystemKey, Set<Topic>> topics = new ConcurrentHashMap<>();

    private final AtomicBoolean systemsCapWarned = new AtomicBoolean();
    private final AtomicBoolean topicsCapWarned = new AtomicBoolean();

    private final Object startupLock = new Object();
    private List<FinishedSpan> held = new ArrayList<>();
    private int dropped;
    private volatile boolean counting;

    public LiveTraffic(Clock clock, SpanSystems spans, DeclaredSystems declared) {
        this.clock = clock;
        this.spans = spans;
        this.declared = declared;
        this.callerTraffic = new CallerTraffic(clock);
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
        callerTraffic.record(CallerAddress.of(request));
    }

    /** Takes back what the trace counted, held spans included, and forgets a system that only it named. */
    @Override
    public void traceDiscarded(String traceId) {
        synchronized (startupLock) {
            held.removeIf(finished -> finished.span().traceId().equals(traceId));
        }
        counters.discard(traceId, seen::remove);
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
        return counters.numbers(window, clock.millis());
    }

    /** The calls of each caller in {@code window}; the callers' addresses are judged by {@code SharedAddresses}. */
    public Map<CallerAddress, Long> callers(TrafficWindow window) {
        return callerTraffic.calls(window);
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
        String traceId = span.traceId();
        // one lock with the counters' own, so a discard never falls between naming a system and counting the call
        synchronized (counters) {
            if (call == null || keepSystem(traceId, call)) {
                counters.count(traceId, TrafficEntries.of(span, type, call), finishedAt);
            }
            if (span.parentId() == null || span.remoteParent()) {
                counters.close(traceId);
            }
        }
    }

    /** False past {@link #MAX_SYSTEMS}. */
    private boolean keepSystem(String traceId, SystemCall call) {
        SystemKey system = call.key();
        boolean named = seen.containsKey(system);
        if (!named && seen.size() >= MAX_SYSTEMS) {
            warnOnce(systemsCapWarned, "systems", MAX_SYSTEMS);
            return false;
        }
        seen.merge(system, call.seen(), SystemDetails::orElse);
        counters.named(traceId, system, !named);
        Topic topic = call.topic();
        if (topic != null) {
            keepTopic(system, topic);
        }
        return true;
    }

    private void keepTopic(SystemKey broker, Topic topic) {
        Set<Topic> named = topics.computeIfAbsent(broker, key -> ConcurrentHashMap.newKeySet());
        if (named.size() >= MAX_TOPICS_PER_BROKER && !named.contains(topic)) {
            warnOnce(topicsCapWarned, "topics per broker", MAX_TOPICS_PER_BROKER);
            return;
        }
        named.add(topic);
    }

    private static void warnOnce(AtomicBoolean warned, String what, int cap) {
        if (warned.compareAndSet(false, true)) {
            log.warn("Peekaboot systems: this run named more than {} {}; the rest are not kept", cap, what);
        }
    }

    private record FinishedSpan(SpanData span, long at) {}
}
