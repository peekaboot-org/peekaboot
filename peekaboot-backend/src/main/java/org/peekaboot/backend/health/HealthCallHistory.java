package org.peekaboot.backend.health;

import static java.util.concurrent.TimeUnit.NANOSECONDS;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.peekaboot.backend.domain.health.HealthCall;
import org.peekaboot.backend.domain.health.HealthReport;

/**
 * The calls to {@code GET /api/health} that started within the last {@link #RETENTION}, at most
 * {@link #CAPACITY} of them, oldest dropped first. It is kept in memory only, so a restart starts it
 * empty. Calls are kept in the order they finished; one that started earlier but finished later is
 * still dropped by its start. Thread-safe: every read and add holds the history's lock.
 */
public final class HealthCallHistory {

    static final Duration RETENTION = Duration.ofHours(24);
    static final int CAPACITY = 10_000;

    /** Drawn once per JVM, so the next run numbers apart from this one. */
    private static final AtomicLong NEXT_NUMBERING =
            new AtomicLong(ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE));

    private final Clock clock;
    private final LongSupplier nanoTicker;
    private final long numbering = NEXT_NUMBERING.getAndIncrement();
    private final Object lock = new Object();
    private final Deque<HealthCall> calls = new ArrayDeque<>();

    /** Guarded by the lock. */
    private long lastId;

    /**
     * {@code nanoTicker} times each call, as {@link System#nanoTime()} does. Ids start at a random
     * point, so an id from before a restart names no call of this history.
     */
    public HealthCallHistory(Clock clock, LongSupplier nanoTicker) {
        this(clock, nanoTicker, ThreadLocalRandom.current().nextInt(0, Integer.MAX_VALUE));
    }

    /** The first call's id is {@code idSeed + 1}. */
    HealthCallHistory(Clock clock, LongSupplier nanoTicker, long idSeed) {
        this.clock = clock;
        this.nanoTicker = nanoTicker;
        this.lastId = idSeed;
    }

    public static HealthCallHistory onSystemClock() {
        return new HealthCallHistory(Clock.systemUTC(), System::nanoTime);
    }

    /** A call beginning now; it is kept once {@link Started#record} is called. */
    public Started start() {
        return new Started(clock.instant(), nanoTicker.getAsLong());
    }

    public List<HealthCall> newestFirst() {
        synchronized (lock) {
            Instant cutoff = pruneAndCutoff();
            return calls.reversed().stream()
                    .filter(call -> !call.start().isBefore(cutoff))
                    .toList();
        }
    }

    public Optional<HealthCall> call(long id) {
        synchronized (lock) {
            Instant cutoff = pruneAndCutoff();
            return calls.stream()
                    .filter(call -> call.id() == id && !call.start().isBefore(cutoff))
                    .findFirst();
        }
    }

    /** Apart from every other history's in this JVM, and from the last run's, so a cursor names one history. */
    public long numbering() {
        return numbering;
    }

    /** What the deque holds, expired calls included: the reads hide those, so only memory shows them. */
    int retained() {
        synchronized (lock) {
            return calls.size();
        }
    }

    private HealthCall add(
            Instant start,
            long durationMs,
            String status,
            int httpStatus,
            Map<String, HealthReport.Component> components) {
        boolean timedOut = anyTimedOut(components);
        synchronized (lock) {
            pruneAndCutoff();
            if (calls.size() == CAPACITY) {
                calls.removeFirst();
            }
            lastId++;
            HealthCall newest = calls.peekLast();
            Map<String, HealthReport.Component> kept =
                    newest == null ? components : sharingDetails(components, newest.components());
            HealthCall call = new HealthCall(lastId, start, durationMs, status, httpStatus, timedOut, kept);
            calls.addLast(call);
            return call;
        }
    }

    /** Drops the head while it started before the cutoff and answers the cutoff. Called under the lock. */
    private Instant pruneAndCutoff() {
        Instant cutoff = clock.instant().minus(RETENTION);
        while (!calls.isEmpty() && calls.getFirst().start().isBefore(cutoff)) {
            calls.removeFirst();
        }
        return cutoff;
    }

    /** Reports are never changed once built, so equal details can be one instance across the calls. */
    private static Map<String, HealthReport.Component> sharingDetails(
            Map<String, HealthReport.Component> fresh, Map<String, HealthReport.Component> stored) {
        Map<String, HealthReport.Component> shared = new LinkedHashMap<>();
        fresh.forEach((name, component) -> {
            HealthReport.Component before = stored.get(name);
            shared.put(name, before == null ? component : sharingDetails(component, before));
        });
        return shared;
    }

    private static HealthReport.Component sharingDetails(HealthReport.Component fresh, HealthReport.Component stored) {
        return new HealthReport.Component(
                fresh.status(),
                fresh.durationMs(),
                fresh.timedOut(),
                stored.details().equals(fresh.details()) ? stored.details() : fresh.details(),
                sharingDetails(fresh.components(), stored.components()),
                fresh.connection());
    }

    private static boolean anyTimedOut(Map<String, HealthReport.Component> components) {
        return components.values().stream()
                .anyMatch(component -> component.timedOut() || anyTimedOut(component.components()));
    }

    /** A call that has begun and is kept once it records how it ended. */
    public final class Started {

        private final Instant start;
        private final long startNanos;

        private Started(Instant start, long startNanos) {
            this.start = start;
            this.startNanos = startNanos;
        }

        public HealthCall record(int httpStatus, String status, Map<String, HealthReport.Component> components) {
            long durationMs = NANOSECONDS.toMillis(nanoTicker.getAsLong() - startNanos);
            return add(start, durationMs, status, httpStatus, components);
        }
    }
}
