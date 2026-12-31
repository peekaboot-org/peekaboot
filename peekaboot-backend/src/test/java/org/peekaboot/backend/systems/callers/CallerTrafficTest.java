package org.peekaboot.backend.systems.callers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.systems.traffic.TrafficWindow;
import org.peekaboot.backend.testsupport.MovableClock;

class CallerTrafficTest {

    /** On a slot's edge in every window. */
    private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");

    private static final CallerAddress ALICE = new CallerAddress("10.0.0.1", null);
    private static final CallerAddress BOB = new CallerAddress("10.0.0.2", "10.0.0.9");

    private final MovableClock clock = new MovableClock(NOW);
    private final CallerTraffic traffic = new CallerTraffic(clock);

    @Test
    void callsAreCountedPerCaller() {
        traffic.record(ALICE);
        traffic.record(ALICE);
        traffic.record(BOB);
        traffic.record(CallerAddress.EXTERNAL);

        assertThat(traffic.calls(TrafficWindow.LAST_15_MINUTES))
                .containsOnly(entry(ALICE, 2L), entry(BOB, 1L), entry(CallerAddress.EXTERNAL, 1L));
    }

    @Test
    void aCallLeavesTheShortWindowButStaysInTheLongOnes() {
        traffic.record(ALICE);
        clock.advance(Duration.ofMinutes(16));

        assertThat(traffic.calls(TrafficWindow.LAST_15_MINUTES)).isEmpty();
        assertThat(traffic.calls(TrafficWindow.LAST_24_HOURS)).containsEntry(ALICE, 1L);
        assertThat(traffic.calls(TrafficWindow.RUN)).containsEntry(ALICE, 1L);
    }

    @Test
    void callersPastTheCapAreCountedWithoutAnAddress() {
        IntStream.range(0, CallerTraffic.CALLERS_PER_SLOT + 5)
                .forEach(i -> traffic.record(new CallerAddress("10.1." + (i / 250) + "." + (i % 250), null)));
        traffic.record(new CallerAddress("10.1.0.0", null));

        Map<CallerAddress, Long> calls = traffic.calls(TrafficWindow.RUN);

        assertThat(calls).hasSize(CallerTraffic.CALLERS_PER_SLOT + 1);
        assertThat(calls).containsEntry(CallerAddress.UNTRACKED, 5L);
        assertThat(calls).containsEntry(new CallerAddress("10.1.0.0", null), 2L);
    }
}
