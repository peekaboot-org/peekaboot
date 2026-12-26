package org.peekaboot.backend.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.health.HealthCall;
import org.peekaboot.backend.domain.health.HealthReport;
import org.peekaboot.backend.testsupport.Latches;
import org.peekaboot.backend.testsupport.MovableClock;
import org.peekaboot.backend.testsupport.ScriptedTicker;

class HealthCallHistoryTest {

    private static final Instant T = Instant.parse("2026-12-19T10:00:00Z");

    private final MovableClock clock = new MovableClock(T);

    private final HealthCallHistory history = new HealthCallHistory(clock, () -> 0L);

    private static HealthReport.Component leaf(boolean timedOut) {
        return new HealthReport.Component("UP", 1L, timedOut, Map.of(), Map.of(), null);
    }

    private static HealthReport.Component composite(Map<String, HealthReport.Component> children) {
        return new HealthReport.Component("UP", 1L, false, Map.of(), children, null);
    }

    private static HealthReport.Component withDetails(Map<String, Object> details) {
        return new HealthReport.Component("UP", 1L, false, details, Map.of(), null);
    }

    // copyValueOf copies the chars into a new String, so two calls give equal strings, not one instance.
    private static String distinctCopy(String text) {
        return String.copyValueOf(text.toCharArray());
    }

    private static HealthCall recordUp(HealthCallHistory history) {
        return history.start().record(200, "UP", Map.of());
    }

    @Test
    void listsCallsNewestFirstWithIdsCountingUpByOne() {
        long first = recordUp(history).id();
        recordUp(history);
        recordUp(history);

        assertThat(history.newestFirst()).extracting(HealthCall::id).containsExactly(first + 2, first + 1, first);
    }

    @Test
    void idsStartOneAboveTheSeedTheHistoryWasGiven() {
        assertThat(recordUp(new HealthCallHistory(clock, () -> 0L, 41)).id()).isEqualTo(42);
        assertThat(recordUp(new HealthCallHistory(clock, () -> 0L, 1_000)).id()).isEqualTo(1_001);
    }

    @Test
    void aCallTimesFromStartToRecordOnTheTicker() {
        HealthCallHistory timed = new HealthCallHistory(clock, ScriptedTicker.of(0, 1_234_000_000));

        HealthCallHistory.Started started = timed.start();
        clock.advance(Duration.ofMinutes(1));
        HealthCall call = started.record(503, "DOWN", Map.of("db", leaf(false)));

        assertThat(call.start()).isEqualTo(T);
        assertThat(call.durationMs()).isEqualTo(1234);
        assertThat(call.httpStatus()).isEqualTo(503);
        assertThat(call.status()).isEqualTo("DOWN");
        assertThat(call.components()).containsOnlyKeys("db");
        assertThat(timed.call(call.id())).contains(call);
    }

    @Test
    void keepsACallThatStartedExactly24HoursAgoAndDropsOneThatStartedEarlier() {
        HealthCall call = recordUp(history);

        clock.set(T.plus(HealthCallHistory.RETENTION));
        assertThat(history.newestFirst()).containsExactly(call);
        assertThat(history.call(call.id())).contains(call);

        clock.advance(Duration.ofMillis(1));
        assertThat(history.newestFirst()).isEmpty();
        assertThat(history.call(call.id())).isEmpty();
    }

    @Test
    void dropsByAgeOnEveryAddToo() {
        recordUp(history);

        clock.set(T.plus(Duration.ofHours(25)));
        HealthCall second = recordUp(history);

        assertThat(history.retained()).isEqualTo(1);
        assertThat(history.newestFirst()).containsExactly(second);
    }

    /** The head is the oldest recorded, not the oldest started, so the read filters what pruning the head leaves. */
    @Test
    void aCallThatStartedEarlierButFinishedLaterIsStillDroppedByItsStart() {
        HealthCallHistory.Started earlier = history.start();
        clock.advance(Duration.ofSeconds(1));
        HealthCallHistory.Started later = history.start();
        HealthCall b = later.record(200, "UP", Map.of());
        HealthCall a = earlier.record(200, "UP", Map.of());

        clock.set(T.plus(HealthCallHistory.RETENTION).plusMillis(500));

        assertThat(a.id()).isEqualTo(b.id() + 1);
        assertThat(history.newestFirst()).containsExactly(b);
        assertThat(history.call(a.id())).isEmpty();
    }

    @Test
    void dropsTheOldestCallOnceTenThousandAreKept() {
        long first = recordUp(history).id();
        for (int i = 1; i <= HealthCallHistory.CAPACITY; i++) {
            recordUp(history);
        }

        List<HealthCall> kept = history.newestFirst();
        assertThat(kept).hasSize(HealthCallHistory.CAPACITY);
        assertThat(history.call(first)).isEmpty();
        assertThat(history.call(first + 1)).isPresent();
        assertThat(kept.getFirst().id()).isEqualTo(first + HealthCallHistory.CAPACITY);
    }

    /** Every adder waits at one gate, so the eight run their records at the same time. */
    @Test
    void concurrentRecordsLoseNoCallAndRepeatNoId() {
        HealthCallHistory shared = new HealthCallHistory(Clock.fixed(T, ZoneOffset.UTC), () -> 0L);
        CountDownLatch gate = new CountDownLatch(1);
        List<Thread> adders = new ArrayList<>();
        for (int thread = 0; thread < 8; thread++) {
            adders.add(Thread.ofPlatform().start(() -> {
                Latches.awaitQuietly(gate);
                for (int i = 0; i < 1_000; i++) {
                    recordUp(shared);
                }
            }));
        }

        gate.countDown();
        adders.forEach(HealthCallHistoryTest::join);

        assertThat(shared.newestFirst()).hasSize(8_000);
        assertThat(shared.newestFirst()).extracting(HealthCall::id).doesNotHaveDuplicates();
    }

    @Test
    void eachHistoryNumbersItsCallsUnderANumberingOfItsOwn() {
        assertThat(new HealthCallHistory(clock, () -> 0L).numbering()).isNotEqualTo(history.numbering());
    }

    @Test
    void aCallIsTimedOutWhereAnyComponentAtAnyDepthIs() {
        HealthCall nested =
                history.start().record(503, "DOWN", Map.of("db", composite(Map.of("a", leaf(false), "b", leaf(true)))));
        HealthCall none = history.start()
                .record(200, "UP", Map.of("db", composite(Map.of("a", leaf(false))), "ping", leaf(false)));

        assertThat(nested.timedOut()).isTrue();
        assertThat(none.timedOut()).isFalse();
    }

    @Test
    void consecutiveCallsShareTheDetailsThatAreEqualAtAnyDepth() {
        history.start()
                .record(
                        200,
                        "UP",
                        Map.of(
                                "db", composite(Map.of("pool", withDetails(Map.of("size", distinctCopy("10"))))),
                                "disk", withDetails(Map.of("free", 1L))));
        history.start()
                .record(
                        200,
                        "UP",
                        Map.of(
                                "db", composite(Map.of("pool", withDetails(Map.of("size", distinctCopy("10"))))),
                                "disk", withDetails(Map.of("free", 1L))));

        List<HealthCall> calls = history.newestFirst();
        HealthReport.Component newestPool =
                calls.get(0).components().get("db").components().get("pool");
        HealthReport.Component olderPool =
                calls.get(1).components().get("db").components().get("pool");
        assertThat(newestPool.details()).isSameAs(olderPool.details());
        assertThat(calls.get(0).components().get("disk").details())
                .isSameAs(calls.get(1).components().get("disk").details());
    }

    @Test
    void detailsThatDifferStayDistinctAndTheRestOfTheComponentStaysItsOwn() {
        history.start().record(200, "UP", Map.of("disk", withDetails(Map.of("free", 1L))));
        history.start()
                .record(
                        503,
                        "DOWN",
                        Map.of(
                                "disk",
                                new HealthReport.Component("DOWN", 7L, true, Map.of("free", 2L), Map.of(), null)));

        List<HealthCall> calls = history.newestFirst();
        HealthReport.Component newest = calls.get(0).components().get("disk");
        assertThat(newest.details())
                .isEqualTo(Map.of("free", 2L))
                .isNotSameAs(calls.get(1).components().get("disk").details());
        assertThat(newest.status()).isEqualTo("DOWN");
        assertThat(newest.durationMs()).isEqualTo(7L);
        assertThat(newest.timedOut()).isTrue();
        assertThat(calls.get(1).components().get("disk").details()).isEqualTo(Map.of("free", 1L));
    }

    @Test
    void aComponentIsMatchedByItsPathAndNotShiftedByAnotherThatCameOrWent() {
        history.start().record(200, "UP", Map.of("a", withDetails(Map.of("v", 1)), "b", withDetails(Map.of("v", 2))));
        history.start().record(200, "UP", Map.of("b", withDetails(Map.of("v", 2))));

        List<HealthCall> calls = history.newestFirst();
        assertThat(calls.get(0).components()).containsOnlyKeys("b");
        assertThat(calls.get(0).components().get("b").details())
                .isSameAs(calls.get(1).components().get("b").details());
    }

    private static void join(Thread thread) {
        try {
            thread.join(Duration.ofSeconds(10));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        assertThat(thread.isAlive()).as("%s finished its records", thread).isFalse();
    }
}
