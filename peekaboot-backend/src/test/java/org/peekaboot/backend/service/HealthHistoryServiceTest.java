package org.peekaboot.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.domain.health.HealthCall;
import org.peekaboot.backend.domain.health.HealthCallSummary;
import org.peekaboot.backend.domain.health.HealthHistoryParameters;
import org.peekaboot.backend.domain.health.HealthHistoryResponse;
import org.peekaboot.backend.domain.health.HealthReport;
import org.peekaboot.backend.health.HealthCallHistory;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.testsupport.MovableClock;

/** Listing and finding calls over a real history whose clock the test moves. */
class HealthHistoryServiceTest {

    private static final Instant T = Instant.parse("2026-12-19T10:00:00Z");

    private final MovableClock clock = new MovableClock(T);

    private final HealthCallHistory history = new HealthCallHistory(clock, () -> 0L);

    private final HealthHistoryService service = new HealthHistoryService(history);

    private static HealthReport.Component leaf(String status, long durationMs, boolean timedOut) {
        return new HealthReport.Component(status, durationMs, timedOut, Map.of("version", "1"), Map.of(), null);
    }

    private static HealthHistoryParameters parameters(
            @Nullable String since, @Nullable String until, @Nullable String limit, @Nullable String cursor) {
        return new HealthHistoryParameters(since, until, limit, cursor);
    }

    private static HealthHistoryParameters limit(String limit) {
        return parameters(null, null, limit, null);
    }

    private HealthCall recordUp() {
        return history.start().record(200, "UP", Map.of("ping", leaf("UP", 1, false)));
    }

    @Test
    void listsNewestFirstWithEveryLeafCheckAndNoDetails() {
        Map<String, HealthReport.Component> databases = new LinkedHashMap<>();
        databases.put("orders", leaf("UP", 40, false));
        databases.put("inventory", leaf("DOWN", 2000, true));
        Map<String, HealthReport.Component> components = new LinkedHashMap<>();
        components.put("ping", leaf("UP", 2, false));
        components.put("db", new HealthReport.Component("DOWN", 2000L, true, Map.of(), databases, null));
        HealthCall older = recordUp();
        clock.advance(Duration.ofSeconds(1));
        HealthCall call = history.start().record(503, "DOWN", components);

        HealthHistoryResponse response = service.list(parameters(null, null, null, null));

        assertThat(response.calls()).extracting(HealthCallSummary::id).containsExactly(call.id(), older.id());
        HealthCallSummary summary = response.calls().getFirst();
        assertThat(summary)
                .isEqualTo(new HealthCallSummary(
                        call.id(),
                        T.plusSeconds(1),
                        call.durationMs(),
                        "DOWN",
                        503,
                        true,
                        List.of(
                                new HealthCallSummary.Check("ping", "UP", 2L, false),
                                new HealthCallSummary.Check("db/orders", "UP", 40L, false),
                                new HealthCallSummary.Check("db/inventory", "DOWN", 2000L, true))));
        assertThat(response.next()).isNull();
    }

    @Test
    void pagesNewestFirstWithACursorAndEndsWithANullNext() {
        long a = recordUp().id();
        long b = recordUp().id();
        long c = recordUp().id();

        HealthHistoryResponse first = service.list(limit("2"));
        HealthHistoryResponse second = service.list(parameters(null, null, "2", first.next()));

        assertThat(first.calls()).extracting(HealthCallSummary::id).containsExactly(c, b);
        assertThat(first.next()).isNotNull();
        assertThat(second.calls()).extracting(HealthCallSummary::id).containsExactly(a);
        assertThat(second.next()).isNull();
        assertThat(service.list(limit("3")).next())
                .as("a page that holds every match")
                .isNull();
    }

    @Test
    void boundsCallsByTheirStartHalfOpen() {
        recordUp();
        clock.advance(Duration.ofSeconds(1));
        HealthCall middle = recordUp();
        clock.advance(Duration.ofSeconds(1));
        recordUp();

        HealthHistoryResponse response = service.list(
                parameters(T.plusSeconds(1).toString(), T.plusSeconds(2).toString(), null, null));

        assertThat(response.calls()).extracting(HealthCallSummary::id).containsExactly(middle.id());
    }

    @Test
    void refusesACursorAnotherHistoryHandedOut() {
        recordUp();
        recordUp();
        String cursor = service.list(limit("1")).next();
        HealthCallHistory restarted = new HealthCallHistory(clock, () -> 0L);
        restarted.start().record(200, "UP", Map.of());

        assertThatThrownBy(() -> new HealthHistoryService(restarted).list(parameters(null, null, null, cursor)))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.problem().parameter()).isEqualTo("cursor");
                    assertThat(e.problem().detail())
                            .isEqualTo("Cursor '" + cursor + "' was handed out before the application restarted,"
                                    + " which numbered everything anew. Read the first page again without a cursor.");
                });
    }

    @ParameterizedTest
    @CsvSource(
            nullValues = "-",
            value = {
                "-, -, 0, -, limit",
                "-, -, 10001, -, limit",
                "yesterday, -, -, -, since",
                "2026-12-19T10:00:01Z, 2026-12-19T10:00:00Z, -, -, until",
                "-, -, -, nope!, cursor"
            })
    void refusesABadParameterNamingIt(
            @Nullable String since,
            @Nullable String until,
            @Nullable String limit,
            @Nullable String cursor,
            String parameter) {
        assertThatThrownBy(() -> service.list(parameters(since, until, limit, cursor)))
                .isInstanceOfSatisfying(
                        ApiProblemException.class,
                        e -> assertThat(e.problem().parameter()).isEqualTo(parameter));
    }

    @Test
    void findsOneCallByItsIdWithItsComponents() {
        HealthCall call = recordUp();
        recordUp();

        assertThat(service.call(String.valueOf(call.id()))).contains(call);
        assertThat(service.call(String.valueOf(call.id())).orElseThrow().components())
                .containsOnlyKeys("ping");
    }

    /** {@code %d} stands for the recorded call's id, so a spelling of it that is not the id itself finds nothing. */
    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc", "", " %d", "%d ", "+%d", "0%d", "%d.0", "%de0", "-%d"})
    void anIdThatIsNotACallsIdAsWrittenFindsNothing(String template) {
        HealthCall call = recordUp();

        assertThat(service.call(template.formatted(call.id()))).isEmpty();
    }

    @Test
    void anIdNoCallWasGivenFindsNothing() {
        long id = recordUp().id();

        assertThat(service.call(String.valueOf(id - 1))).isEmpty();
        assertThat(service.call(String.valueOf(id + 1))).isEmpty();
        assertThat(service.call(String.valueOf(Long.MAX_VALUE))).isEmpty();
    }
}
