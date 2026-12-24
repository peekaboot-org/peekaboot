package org.peekaboot.backend.sqlstudio.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.sqlstudio.SqlCall;
import org.peekaboot.backend.sqlstudio.StatementRefusedException;
import org.peekaboot.backend.sqlstudio.StudioBusyException;

class AcceptedIdsTest {

    private final AcceptedIds ids = new AcceptedIds();

    @Test
    void anIdRunsOnceAlsoWhenTheDatabaseFailedIt() {
        assertThatThrownBy(() -> ids.once("a", true, failing(new SQLException("broken"))))
                .hasMessage("broken");

        assertThat(runs("a")).isFalse();
        assertThat(runs("b")).isTrue();
        assertThat(runs("b")).isFalse();
    }

    @Test
    void aCallRefusedBeforeItRanLeavesItsIdFree() {
        assertThatThrownBy(() -> ids.once("a", true, failing(new StudioBusyException())))
                .isInstanceOf(StudioBusyException.class);
        assertThatThrownBy(() -> ids.once("a", true, failing(new StatementRefusedException("no"))))
                .isInstanceOf(StatementRefusedException.class);

        assertThat(runs("a")).isTrue();
    }

    /** In many rounds that start at once each, since threads that share an unguarded set only sometimes both pass. */
    @Test
    void ofManyThreadsWithOneIdOneRuns() {
        int threads = 8;
        CyclicBarrier start = new CyclicBarrier(threads);
        AtomicReferenceArray<AcceptedIds> rounds = new AtomicReferenceArray<>(2_000);
        AtomicIntegerArray runs = new AtomicIntegerArray(rounds.length());
        IntStream.range(0, rounds.length()).forEach(round -> rounds.set(round, new AcceptedIds()));
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            for (int thread = 0; thread < threads; thread++) {
                executor.execute(() -> {
                    for (int round = 0; round < rounds.length(); round++) {
                        awaitAll(start);
                        if (runs(rounds.get(round), "a")) {
                            runs.incrementAndGet(round);
                        }
                    }
                });
            }
        }

        assertThat(IntStream.range(0, runs.length()).map(runs::get)).containsOnly(1);
    }

    @Test
    void onlyTheOldestIdsAreForgotten() {
        IntStream.rangeClosed(0, AcceptedIds.LIMIT).forEach(n -> runs("id " + n));

        assertThat(runs("id " + AcceptedIds.LIMIT)).isFalse();
        assertThat(runs("id 1")).isFalse();
        assertThat(runs("id 0")).isTrue();
    }

    private static void awaitAll(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean runs(String id) {
        return runs(ids, id);
    }

    private static boolean runs(AcceptedIds ids, String id) {
        try {
            return ids.once(id, false, () -> true);
        } catch (StatementRepeatedException e) {
            return false;
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private static SqlCall<Object> failing(Exception failure) {
        return () -> {
            if (failure instanceof SQLException e) {
                throw e;
            }
            throw (RuntimeException) failure;
        };
    }
}
