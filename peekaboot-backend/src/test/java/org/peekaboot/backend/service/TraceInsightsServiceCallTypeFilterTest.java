package org.peekaboot.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.peekaboot.backend.testsupport.Spans.asyncTask;
import static org.peekaboot.backend.testsupport.Spans.redisCommand;
import static org.peekaboot.backend.testsupport.Spans.span;
import static org.peekaboot.backend.testsupport.TraceListings.listing;

import io.micrometer.tracing.Span;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.trace.BucketCounts;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.domain.trace.TraceListResponse;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.testsupport.ConnectedSystems;
import org.peekaboot.backend.testsupport.TraceListings;

/** The {@code callType} filter of {@link TraceInsightsService#listTraces}: a row matches when a span of it has one of the types. */
class TraceInsightsServiceCallTypeFilterTest extends TraceInsightsServiceTestBase {

    @Test
    void listsTheTracesThatHoldASpanOfTheType() {
        addRequest("plain", 200);
        addRequestWithQuery("sql", "SELECT 1");
        addRequestWithRedisCommand("redis");

        assertThat(listedIds(listing().callType("sql"))).containsExactly("sql");
        assertThat(listedIds(listing().callType("DATA_STORE"))).containsExactly("redis");
        assertThat(listedIds(listing().callType("incoming"))).containsExactly("redis", "sql", "plain");
    }

    @Test
    void severalTypesListTheTracesHoldingAnyOfThem() {
        addRequest("plain", 200);
        addRequestWithQuery("sql", "SELECT 1");
        addRequestWithRedisCommand("redis");

        assertThat(listedIds(listing().callType("sql,data_store"))).containsExactly("redis", "sql");
        assertThat(listedIds(listing().callType(" Sql , SQL "))).containsExactly("sql");
    }

    @Test
    void aBlankTypeFiltersNothing() {
        addRequest("plain", 200);

        assertThat(listedIds(listing().callType(" "))).containsExactly("plain");
        assertThat(service.listTraces(listing().rootActionType("*").callType("").build())
                        .filteredBucketCounts())
                .isNull();
    }

    @Test
    void systemCombinesWithCallTypeByAnd() {
        service = newService(store, ConnectedSystems.declaring(store));
        addRequestWithQuery("sql-orders", "SELECT 1", "orders-db");
        addRequestWithQuery("sql-other", "SELECT 1", "other-db");
        addRequestWithRedisCommand("redis");

        assertThat(listedIds(listing().system("orders-db").callType("sql"))).containsExactly("sql-orders");
        assertThat(listedIds(listing().system("orders-db").callType("data_store")))
                .isEmpty();
        assertThat(listedIds(listing().system("orders-db").callType("sql,data_store")))
                .containsExactly("sql-orders");
    }

    @Test
    void refusesAnUnknownTypeNamingTheAcceptedOnes() {
        assertThatThrownBy(
                        () -> service.listTraces(listing().callType("sql,bogus").build()))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.problem().parameter()).isEqualTo("callType");
                    assertThat(e.problem().detail())
                            .startsWith("Unknown callType 'bogus'.")
                            .contains("INCOMING", "SQL", "DATA_STORE", "APP_CODE");
                });
    }

    @Test
    void refusesAnEmptyTypeInTheList() {
        assertThatThrownBy(() -> service.listTraces(listing().callType("sql,").build()))
                .isInstanceOf(ApiProblemException.class);
    }

    @Test
    void refusesAnUnknownTypeWithTracingOff() {
        assertThatThrownBy(() ->
                        newService(null).listTraces(listing().callType("bogus").build()))
                .isInstanceOf(ApiProblemException.class);
    }

    /** The request's row holds the statement through its task, and the task's own row does. The task that ran none has a row, but no statement in it. */
    @Test
    void anAsyncRowMatchesOnTheSpansOfItsOwnSubtree() {
        addTraceWithAsyncQuery("t1", "SELECT 1");
        store.addSpan(
                asyncTask("quiet-t1").in("t1").parent("span-t1").at(40, 100).build());

        assertThat(rowsOf(listing().rootActionType("*").callType("sql")))
                .containsExactlyInAnyOrder(
                        tuple("t1", RootActionType.HTTP_REQUEST), tuple("t1", RootActionType.ASYNC_TASK));
        assertThat(rowsOf(listing().rootActionType("*").callType("background")))
                .containsExactlyInAnyOrder(
                        tuple("t1", RootActionType.HTTP_REQUEST),
                        tuple("t1", RootActionType.ASYNC_TASK),
                        tuple("t1", RootActionType.ASYNC_TASK));
    }

    /** The request's own row holds no statement either, since the task ran none. */
    @Test
    void aTaskWithoutTheTypeIsNotListedForIt() {
        addTraceWithAsyncWork("t1", 50, 100);
        addRequestWithQuery("t2", "SELECT 1");

        assertThat(rowsOf(listing().rootActionType("*").callType("sql")))
                .containsExactly(tuple("t2", RootActionType.HTTP_REQUEST));
    }

    @Test
    void appCodeMatchesATraceWithAnInternalSpan() {
        addRequest("plain", 200);
        store.addSpan(span("inner-with-code")
                .in("with-code")
                .parent("span-with-code")
                .named("service method")
                .at(1, 5)
                .build());
        store.addSpan(rootSpan("with-code", "op", Span.Kind.SERVER, 20).build());

        assertThat(listedIds(listing().callType("app_code"))).containsExactly("with-code");
    }

    @Test
    void theTypeNarrowsTheFilteredCountsToTheTracesHoldingIt() {
        addRequest("plain", 200);
        addRequestWithQuery("sql", "SELECT 1");

        TraceListResponse response =
                service.listTraces(listing().callType("sql").build());

        assertThat(response.bucketCounts()).isEqualTo(new BucketCounts(2, 0, 0));
        assertThat(response.filteredBucketCounts()).isEqualTo(new BucketCounts(1, 0, 0));
    }

    private List<Tuple> rowsOf(TraceListings.Builder listing) {
        return service.listTraces(listing.build()).traces().stream()
                .map(row -> tuple(row.summary().traceId(), row.summary().rootActionType()))
                .toList();
    }

    private void addRequestWithQuery(String traceId, String sql) {
        addRequestWithQuery(traceId, sql, "orders-db");
    }

    private void addRequestWithQuery(String traceId, String sql, String pool) {
        addRequest(traceId, 200);
        store.addSpan(span("db-" + traceId)
                .in(traceId)
                .parent("span-" + traceId)
                .named("SELECT users")
                .kind(Span.Kind.CLIENT)
                .at(1, 2)
                .tags(Map.of("db.system", "postgresql", "db.statement", sql))
                .tag("jdbc.datasource.pool", pool)
                .build());
    }

    private void addRequestWithRedisCommand(String traceId) {
        addRequest(traceId, 200);
        store.addSpan(redisCommand("cmd-" + traceId, "GET")
                .in(traceId)
                .parent("span-" + traceId)
                .at(1, 2)
                .build());
    }
}
