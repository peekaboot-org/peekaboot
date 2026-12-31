package org.peekaboot.backend.systems.callers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.dns.ScriptedPtrLookup;

class SharedAddressesTest {

    private final ScriptedPtrLookup dns = new ScriptedPtrLookup();
    private final ReverseDns resolver = dns.resolver();

    @AfterEach
    void closeResolver() {
        dns.release();
        resolver.close();
    }

    private static CallerAddress caller(int number) {
        return new CallerAddress("10.0.0." + number, null);
    }

    /** Caller {@code n} made {@code n} calls, so the highest numbers are the busiest. */
    private static Map<CallerAddress, Long> callers(int count) {
        Map<CallerAddress, Long> window = new HashMap<>();
        IntStream.rangeClosed(1, count).forEach(number -> window.put(caller(number), (long) number));
        return window;
    }

    /** Judges until every listed address has its answer: the lookups run in the background. */
    private Callers judgedOnceResolved(Map<CallerAddress, Long> window) {
        await().untilAsserted(() ->
                assertThat(SharedAddresses.judge(window, resolver).listed()).noneMatch(CallerRow::namesPending));
        return SharedAddresses.judge(window, resolver);
    }

    @Test
    void nineCallersAreAllListedAndResolved() {
        Map<CallerAddress, Long> window = callers(9);
        window.keySet().forEach(caller -> dns.answer(caller.address(), "host-" + caller.address()));

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.distinct()).isEqualTo(9);
        assertThat(judged.listed()).hasSize(9);
        assertThat(judged.more()).isZero();
        assertThat(judged.moreCalls()).isZero();
        assertThat(judged.listed()).allSatisfy(row -> assertThat(row.names()).containsExactly("host-" + row.address()));
        assertThat(dns.asked()).hasSize(9);
    }

    @Test
    void tenCallersListTheTenBusiestAndCountTheRest() {
        Map<CallerAddress, Long> window = callers(12);

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.distinct()).isEqualTo(12);
        assertThat(judged.more()).isEqualTo(2);
        assertThat(judged.moreCalls()).isEqualTo(1 + 2);
        assertThat(judged.listed())
                .extracting(CallerRow::calls)
                .containsExactly(12L, 11L, 10L, 9L, 8L, 7L, 6L, 5L, 4L, 3L);
        assertThat(dns.asked()).doesNotContain("10.0.0.1", "10.0.0.2");
        assertThat(dns.asked()).hasSize(10);
    }

    @Test
    void callsPastTheCallersKeptAreCountedAsMore() {
        Map<CallerAddress, Long> window = callers(3);
        window.put(CallerAddress.UNTRACKED, 40L);

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.listed()).hasSize(3);
        assertThat(judged.more()).isZero();
        assertThat(judged.moreCalls()).isEqualTo(40);
    }

    @Test
    void anAddressWithElevenNamesIsShownRaw() {
        Map<CallerAddress, Long> window = callers(2);
        dns.answer(
                "10.0.0.1",
                IntStream.range(0, 11)
                        .mapToObj(n -> "ec2-" + n + ".compute.example")
                        .toArray(String[]::new));
        dns.answer("10.0.0.2", "app.example");

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.listed())
                .filteredOn(row -> "10.0.0.1".equals(row.address()))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.names()).isEmpty();
                    assertThat(row.shared()).isTrue();
                });
        assertThat(judged.listed())
                .filteredOn(row -> "10.0.0.2".equals(row.address()))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.names()).containsExactly("app.example");
                    assertThat(row.shared()).isFalse();
                });
    }

    @Test
    void aNameSharedByTenCallersMarksThemShared() {
        Map<CallerAddress, Long> window = callers(10);
        window.keySet().forEach(caller -> dns.answer(caller.address(), "gateway.example"));

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.listed()).hasSize(10).allSatisfy(row -> {
            assertThat(row.shared()).isTrue();
            assertThat(row.names()).isEmpty();
        });
    }

    @Test
    void aNameSharedByNineListedAndFortyUnlistedCallersMarksThemShared() {
        Map<CallerAddress, Long> window = new HashMap<>();
        for (int number = 1; number <= 9; number++) {
            window.put(caller(number), 1000L + number);
            dns.answer(caller(number).address(), "gateway.example");
        }
        window.put(caller(10), 1010L);
        dns.answer(caller(10).address(), "own.example");
        for (int number = 11; number <= 50; number++) {
            window.put(caller(number), (long) number);
            dns.answer(caller(number).address(), "gateway.example");
            resolver.namesOf(caller(number).address());
        }
        for (int number = 11; number <= 50; number++) {
            String unlisted = caller(number).address();
            await().untilAsserted(
                            () -> assertThat(resolver.cachedNamesOf(unlisted)).isPresent());
        }

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.listed()).hasSize(10);
        assertThat(dns.asked().stream().distinct()).hasSize(50);
        assertThat(judged.listed())
                .filteredOn(row -> !"10.0.0.10".equals(row.address()))
                .hasSize(9)
                .allSatisfy(row -> assertThat(row.shared()).isTrue());
        assertThat(judged.listed())
                .filteredOn(row -> "10.0.0.10".equals(row.address()))
                .singleElement()
                .satisfies(row -> assertThat(row.shared()).isFalse());
    }

    @Test
    void aNameSharedByNineCallersIsShownAsItIs() {
        Map<CallerAddress, Long> window = callers(9);
        window.keySet().forEach(caller -> dns.answer(caller.address(), "gateway.example"));

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.listed()).allSatisfy(row -> {
            assertThat(row.shared()).isFalse();
            assertThat(row.names()).containsExactly("gateway.example");
        });
    }

    @Test
    void oneAddressSeenThroughTwoPeersCountsOnceForASharedName() {
        Map<CallerAddress, Long> window = callers(8);
        window.put(new CallerAddress("10.0.0.1", "10.9.9.9"), 1L);
        window.put(new CallerAddress("10.0.0.1", "10.9.9.8"), 1L);
        window.keySet().forEach(caller -> dns.answer(caller.address(), "gateway.example"));

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.listed()).hasSize(10).noneMatch(CallerRow::shared);
    }

    @Test
    void externalClientsAreOneRowOutsideTheCount() {
        Map<CallerAddress, Long> window = callers(3);
        window.put(CallerAddress.EXTERNAL, 25L);

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.externalCalls()).isEqualTo(25);
        assertThat(judged.distinct()).isEqualTo(3);
        assertThat(judged.listed()).hasSize(3);
        assertThat(dns.asked()).hasSize(3);
    }

    @Test
    void externalClientsAloneListNothing() {
        Callers judged = SharedAddresses.judge(Map.of(CallerAddress.EXTERNAL, 4L), resolver);

        assertThat(judged).isEqualTo(new Callers(0, List.of(), 4, 0, 0));
    }

    @Test
    void pendingNamesAreFlagged() {
        dns.hold();
        Map<CallerAddress, Long> window = callers(1);

        Callers judged = SharedAddresses.judge(window, resolver);

        assertThat(judged.listed()).singleElement().satisfies(row -> {
            assertThat(row.namesPending()).isTrue();
            assertThat(row.names()).isEmpty();
        });
    }

    @Test
    void theViaStaysOnItsRow() {
        Map<CallerAddress, Long> window = Map.of(new CallerAddress("198.51.100.4", "10.0.0.2"), 3L);

        Callers judged = judgedOnceResolved(window);

        assertThat(judged.listed()).singleElement().satisfies(row -> {
            assertThat(row.address()).isEqualTo("198.51.100.4");
            assertThat(row.via()).isEqualTo("10.0.0.2");
        });
    }
}
