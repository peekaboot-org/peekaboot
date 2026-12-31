package org.peekaboot.backend.systems;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.dns.ScriptedPtrLookup;
import org.peekaboot.backend.domain.systems.BrokerEntry;
import org.peekaboot.backend.domain.systems.HttpApiEntry;
import org.peekaboot.backend.domain.systems.OutgoingSystem;
import org.peekaboot.backend.domain.systems.RouteEntry;
import org.peekaboot.backend.domain.systems.SystemsResponse;
import org.peekaboot.backend.domain.systems.Traffic;
import org.peekaboot.backend.mapper.trace.CallTargets;
import org.peekaboot.backend.mapper.trace.SqlFormatter;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.service.TraceInsightsService;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.backend.systems.callers.CallerRow;
import org.peekaboot.backend.systems.callers.Callers;
import org.peekaboot.backend.systems.config.HttpService;
import org.peekaboot.backend.systems.traffic.LiveTraffic;
import org.peekaboot.backend.systems.traffic.TrafficWindow;
import org.peekaboot.backend.testsupport.MovableClock;
import org.peekaboot.backend.testsupport.RequestCompletedEvents;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.testsupport.TraceListings;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.backend.tracing.tags.AsyncTaskMarker;

/** The systems view over a real store and counters; a restart keeps the store and builds the rest again. */
class SystemsServiceTest {

    private static final Instant RUN = Instant.parse("2026-12-30T08:00:00Z");
    private static final Instant NEXT_RUN = Instant.parse("2026-12-30T09:30:00Z");
    private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");

    private static final SystemKey ORDERS = SystemKey.sqlPool("orders-db");
    private static final SystemKey MAIL = SystemKey.mail("smtp.example.org:587");
    private static final String PROFILE_URL = "http://127.0.0.1:18093/profiles/7";

    private static final TrafficWindow FIFTEEN_MINUTES = TrafficWindow.LAST_15_MINUTES;

    private final MovableClock clock = new MovableClock(NOW);
    private final InMemoryTraceStore store = TraceStores.withDefaults();
    private final ScriptedPtrLookup dns = new ScriptedPtrLookup();
    private final ReverseDns resolver = dns.resolver();

    private App app = new App(store, RUN);

    @AfterEach
    void closeResolver() {
        dns.release();
        resolver.close();
    }

    /** One run of the app over a store: its counters, catalogue and service, as a start builds them. */
    private final class App {

        private final InMemoryTraceStore appStore;
        private final LiveTraffic live;
        private final SystemCatalogues catalogues;
        private final SystemsService service;

        private App(InMemoryTraceStore appStore, Instant start) {
            this.appStore = appStore;
            DeclaredSystems declared = new DeclaredSystems(
                    () -> List.of(() -> List.of(
                            new DeclaredSystem(ORDERS, SystemDetails.empty().withPool("orders-db")),
                            new DeclaredSystem(
                                    MAIL, SystemDetails.empty().withHosts(List.of("smtp.example.org:587"))))),
                    () -> null,
                    () -> List.of(
                            httpService("app.profile-service.url", List.of()),
                            httpService("app.shipping-service.url", List.of("status", "503"))),
                    List::of,
                    () -> 0);
            SpanSystems spans = new SpanSystems(new MaskingEngine());
            live = new LiveTraffic(clock, spans, declared);
            catalogues = new SystemCatalogues(declared, spans, live::seen, () -> appStore);
            service = new SystemsService(catalogues, live, () -> appStore, resolver);
            live.markReady();
            appStore.markRunStarted(start);
        }

        private void record(SpanData... spans) {
            for (SpanData finished : spans) {
                appStore.addSpan(finished);
                live.spanFinished(finished);
            }
        }

        private void answered(RequestCompletedEvent request) {
            appStore.setRequest(request);
            live.requestCompleted(request);
        }

        private SystemsResponse systems() {
            return systems(FIFTEEN_MINUTES);
        }

        private SystemsResponse systems(TrafficWindow window) {
            return service.systems(null, window);
        }

        private TraceInsightsService traces() {
            return new TraceInsightsService(
                    appStore,
                    new MaskingEngine(),
                    SqlFormatter.NONE,
                    new PeekabootTracingProperties(),
                    new StackTraceRules(List.of(), List.of()),
                    CallTargets.NONE,
                    catalogues);
        }
    }

    private static HttpService httpService(String key, List<String> path) {
        return new HttpService(key, "http", "127.0.0.1", 18093, path, "http://127.0.0.1:18093");
    }

    private void restart() {
        app.appStore.beginRun(null);
        app = new App(app.appStore, NEXT_RUN);
    }

    private static String rootOf(String traceId) {
        return "request-" + traceId;
    }

    private static SpanData request(String traceId, String method, String route, String status) {
        return span(rootOf(traceId))
                .in(traceId)
                .named("http " + method.toLowerCase(Locale.ROOT) + " " + route)
                .kind(Span.Kind.SERVER)
                .at(0, 40)
                .tag("http.request.method", method)
                .tag("http.route", route)
                .tag("http.response.status_code", status)
                .build();
    }

    private static SpanData request(String traceId) {
        return request(traceId, "GET", "/orders", "200");
    }

    private static Spans.SpanBuilder statement(String traceId, String spanId) {
        return span(spanId)
                .in(traceId)
                .parent(rootOf(traceId))
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(1, 10)
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", "orders-db");
    }

    private static SpanData profileCall(String traceId, String spanId) {
        return span(spanId)
                .in(traceId)
                .parent(rootOf(traceId))
                .named("http get")
                .kind(Span.Kind.CLIENT)
                .at(2, 20)
                .tag("http.url", PROFILE_URL)
                .tag("method", "GET")
                .build();
    }

    private static Spans.SpanBuilder kafka(String traceId, String spanId, Span.Kind kind, String topic) {
        return span(spanId)
                .in(traceId)
                .named(topic + " " + (kind == Span.Kind.PRODUCER ? "send" : "process"))
                .kind(kind)
                .at(1, 4)
                .tag("messaging.system", "kafka")
                .tag("peer.service", "Apache Kafka: abc")
                .tag(kind == Span.Kind.PRODUCER ? "messaging.destination.name" : "messaging.source.name", topic);
    }

    private static SpanData sent(String traceId, String spanId, String topic) {
        return kafka(traceId, spanId, Span.Kind.PRODUCER, topic)
                .parent(rootOf(traceId))
                .build();
    }

    /** A listener's span roots a trace of its own. */
    private static SpanData consumed(String traceId, String topic) {
        return kafka(traceId, rootOf(traceId), Span.Kind.CONSUMER, topic).build();
    }

    private static SpanData scheduledRun(String traceId) {
        return span(rootOf(traceId))
                .in(traceId)
                .named("report job")
                .at(0, 50)
                .tag("code.namespace", "com.example.Reports")
                .tag("code.function", "nightly")
                .build();
    }

    private static OutgoingSystem outgoing(SystemsResponse response, String name) {
        return response.outgoing().stream()
                .filter(system -> system.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + name + " among " + response.outgoing()));
    }

    private void placeOrder(String traceId, int statements, boolean failing) {
        for (int i = 0; i < statements; i++) {
            Spans.SpanBuilder query = statement(traceId, traceId + "-s" + i);
            app.record(
                    failing && i == 0
                            ? query.exception("java.sql.SQLException", "deadlock")
                                    .build()
                            : query.build());
        }
        app.record(profileCall(traceId, traceId + "-profile"), request(traceId));
    }

    @Test
    void outgoingSystemsCarryCountersAndStoredTraceCounts() {
        placeOrder("t1", 2, false);
        placeOrder("t2", 1, true);

        SystemsResponse response = app.systems();

        assertThat(response.outgoing())
                .extracting(OutgoingSystem::name)
                .containsExactly("orders-db", "profile-service", "shipping-service", "SMTP smtp.example.org");
        assertThat(outgoing(response, "orders-db").traffic())
                .isEqualTo(new Traffic(
                        3,
                        1,
                        10L,
                        2,
                        Map.of("system", "orders-db", "run", RUN.toString()),
                        Map.of("failedSystem", "orders-db", "run", RUN.toString())));
        assertThat(outgoing(response, "profile-service").traffic().calls()).isEqualTo(2);
        assertThat(outgoing(response, "profile-service").traffic().storedTraces())
                .isEqualTo(2);
        assertThat(outgoing(response, "orders-db").namedFrom()).isEqualTo(NamedFrom.POOL);
        assertThat(response.run()).isEqualTo(RUN);
        assertThat(response.running()).isTrue();
        assertThat(response.complete()).isTrue();
    }

    @Test
    void aDeclaredSystemNeverCalledIsIdle() {
        placeOrder("t1", 1, false);

        SystemsResponse response = app.systems();

        assertThat(outgoing(response, "shipping-service").idle()).isTrue();
        assertThat(outgoing(response, "profile-service").idle()).isFalse();
        assertThat(outgoing(response, "orders-db").idle()).isFalse();
    }

    /** Idle reads the whole run, so a call older than the window, whose trace is gone, still counts. */
    @Test
    void aSystemCalledBeforeTheWindowIsNotIdle() {
        placeOrder("t1", 1, false);
        store.discard("t1");
        clock.advance(Duration.ofMinutes(20));

        OutgoingSystem orders = outgoing(app.systems(), "orders-db");

        assertThat(orders.traffic().calls()).isZero();
        assertThat(orders.idle()).isFalse();
    }

    /** A stored call says the run used the system just as a counted one does. */
    @Test
    void aSystemOnlyAStoredTraceCallsIsNotIdle() {
        store.addSpan(statement("t1", "t1-s0").build());
        store.addSpan(request("t1"));

        OutgoingSystem orders = outgoing(app.systems(), "orders-db");

        assertThat(orders.traffic().calls()).isZero();
        assertThat(orders.traffic().storedTraces()).isEqualTo(1);
        assertThat(orders.idle()).isFalse();
    }

    /** Boot traces no mail it sends, so nothing can tell an unused mail server from a busy one. */
    @Test
    void aMailServerIsNeverIdleSinceItsCallsAreNotTraced() {
        OutgoingSystem mail = outgoing(app.systems(), "SMTP smtp.example.org");

        assertThat(mail.kind()).isEqualTo(SystemKind.MAIL);
        assertThat(mail.callsTraced()).isFalse();
        assertThat(mail.idle()).isFalse();
        assertThat(outgoing(app.systems(), "shipping-service").callsTraced()).isTrue();
    }

    @Test
    void theWindowNarrowsTheCountersButNotTheStoredCounts() {
        placeOrder("t1", 1, false);
        clock.advance(Duration.ofMinutes(20));
        placeOrder("t2", 1, false);

        SystemsResponse lastQuarter = app.systems(TrafficWindow.LAST_15_MINUTES);
        SystemsResponse lastDay = app.systems(TrafficWindow.LAST_24_HOURS);
        SystemsResponse wholeRun = app.systems(TrafficWindow.RUN);

        assertThat(outgoing(lastQuarter, "orders-db").traffic().calls()).isEqualTo(1);
        assertThat(outgoing(lastDay, "orders-db").traffic().calls()).isEqualTo(2);
        assertThat(outgoing(wholeRun, "orders-db").traffic().calls()).isEqualTo(2);
        assertThat(List.of(lastQuarter, lastDay, wholeRun))
                .extracting(
                        response -> outgoing(response, "orders-db").traffic().storedTraces())
                .containsOnly(2);
        assertThat(lastQuarter.window()).isEqualTo(TrafficWindow.LAST_15_MINUTES);
        assertThat(lastDay.window()).isEqualTo(TrafficWindow.LAST_24_HOURS);
        assertThat(wholeRun.window()).isEqualTo(TrafficWindow.RUN);
        assertThat(lastQuarter.windows()).containsExactly("15m", "24h", "run");
    }

    @Test
    void anEndedRunIsServedFromItsStoredTracesAlone() {
        placeOrder("t1", 2, false);
        placeOrder("t2", 1, true);
        restart();

        SystemsResponse ended = app.service.systems(RUN, FIFTEEN_MINUTES);

        assertThat(ended.run()).isEqualTo(RUN);
        assertThat(ended.running()).isFalse();
        assertThat(ended.complete()).isFalse();
        assertThat(ended.window()).isNull();
        // the run's configuration is gone, so a service is named by its host and nothing is idle
        assertThat(ended.outgoing()).extracting(OutgoingSystem::name).containsExactly("orders-db", "127.0.0.1:18093");
        assertThat(ended.outgoing()).noneMatch(OutgoingSystem::idle);
        assertThat(outgoing(ended, "orders-db").traffic())
                .isEqualTo(new Traffic(
                        3,
                        1,
                        10L,
                        2,
                        Map.of("system", "orders-db", "run", RUN.toString()),
                        Map.of("failedSystem", "orders-db", "run", RUN.toString())));
        assertThat(ended.incoming().http()).isNotNull();
        assertThat(ended.incoming().http().traffic().calls()).isEqualTo(2);
    }

    /** The tab counts what the listing lists by default, so a system only an evicted error trace called is no row. */
    @Test
    void anEndedRunListsNoSystemOnlyATraceOutsideTheListingCalled() {
        app = new App(TraceStores.with(properties -> properties.setMaxTraces(1)), RUN);
        app.record(
                kafka("t1", "t1-send", Span.Kind.PRODUCER, "orders.placed")
                        .parent(rootOf("t1"))
                        .exception("java.io.IOException", "broker down")
                        .build(),
                request("t1"));
        placeOrder("t2", 1, false);
        restart();

        SystemsResponse ended = app.service.systems(RUN, FIFTEEN_MINUTES);

        assertThat(ended.outgoing()).extracting(OutgoingSystem::kind).doesNotContain(SystemKind.MESSAGING);
        assertThat(ended.outgoing()).extracting(OutgoingSystem::name).contains("orders-db");
    }

    /** A restart's store still holds the ended run's traces, which neither count nor name anything now. */
    @Test
    void theRunningAppCountsNothingOfAnEndedRun() {
        placeOrder("t1", 1, false);
        restart();

        SystemsResponse current = app.systems(TrafficWindow.RUN);

        assertThat(current.run()).isEqualTo(NEXT_RUN);
        assertThat(outgoing(current, "orders-db").traffic())
                .isEqualTo(new Traffic(
                        0,
                        0,
                        null,
                        0,
                        Map.of("system", "orders-db", "run", NEXT_RUN.toString()),
                        Map.of("failedSystem", "orders-db", "run", NEXT_RUN.toString())));
        assertThat(outgoing(current, "orders-db").idle()).isTrue();
        assertThat(current.incoming().http()).isNull();
    }

    @Test
    void theRunsAreTheRunningAppsThenTheEndedOnesNewestFirst() {
        placeOrder("t1", 1, false);
        store.beginRun(null);
        Instant middle = Instant.parse("2026-12-30T09:00:00Z");
        app = new App(store, middle);
        placeOrder("t2", 1, false);
        restart();

        assertThat(app.systems().runs()).containsExactly(NEXT_RUN, middle, RUN);
    }

    @Test
    void aRunNoStoredTraceBelongsToIsNotFound() {
        placeOrder("t1", 1, false);

        assertThatThrownBy(() -> app.service.systems(Instant.parse("2026-12-29T08:00:00Z"), FIFTEEN_MINUTES))
                .isInstanceOfSatisfying(
                        ApiProblemException.class,
                        refusal -> assertThat(refusal.problem().status()).isEqualTo(404));
    }

    @Test
    void theRunningAppsOwnStartServesItsCounters() {
        placeOrder("t1", 1, false);

        SystemsResponse response = app.service.systems(RUN, FIFTEEN_MINUTES);

        assertThat(response.running()).isTrue();
        assertThat(response.complete()).isTrue();
    }

    @Test
    void aTopicUsedBothWaysAppearsInBothTables() {
        app.record(sent("t1", "send-placed", "orders.placed"), request("t1"));
        app.record(consumed("t2", "orders.placed"));
        app.record(consumed("t3", "returns.requested"));

        SystemsResponse response = app.systems();

        assertThat(response.incoming().brokers()).singleElement().satisfies(broker -> {
            assertThat(broker.system()).isEqualTo("Kafka");
            assertThat(broker.topics()).containsExactly("orders.placed", "returns.requested");
            assertThat(broker.traffic().calls()).isEqualTo(2);
        });
        assertThat(outgoing(response, "Kafka").topics()).containsExactly("orders.placed");
        assertThat(outgoing(response, "Kafka").traffic().calls()).isEqualTo(1);
    }

    @Test
    void incomingListsTheApiTopRoutesBrokersAndScheduledTasks() {
        int trace = 0;
        for (int route = 1; route <= 7; route++) {
            for (int call = 0; call < route; call++) {
                app.record(request("r" + trace, "GET", "/route" + route, "200"));
                trace++;
            }
        }
        app.record(request("failing", "GET", "/route7", "503"));
        app.record(consumed("c1", "orders.placed"));
        app.record(scheduledRun("job"));

        SystemsResponse response = app.systems();

        HttpApiEntry http = response.incoming().http();
        assertThat(http).isNotNull();
        assertThat(http.traffic().calls()).isEqualTo(1 + 2 + 3 + 4 + 5 + 6 + 7 + 1);
        assertThat(http.traffic().errors()).isEqualTo(1);
        assertThat(http.traffic().traces()).isEqualTo(Map.of("rootActionType", "HTTP_REQUEST", "run", RUN.toString()));
        assertThat(http.routeCount()).isEqualTo(7);
        assertThat(http.topRoutes())
                .extracting(RouteEntry::route)
                .containsExactly("/route7", "/route6", "/route5", "/route4", "/route3");
        assertThat(http.topRoutes().getFirst().traffic())
                .isEqualTo(new Traffic(
                        8,
                        1,
                        40L,
                        8,
                        Map.of("route", "/route7", "run", RUN.toString()),
                        Map.of("route", "/route7", "outcome", "ERROR", "run", RUN.toString())));
        assertThat(response.incoming().brokers())
                .extracting(BrokerEntry::system, BrokerEntry::topics)
                .containsExactly(tuple("Kafka", List.of("orders.placed")));
        assertThat(response.incoming().scheduled()).isNotNull();
        assertThat(response.incoming().scheduled().traffic().calls()).isEqualTo(1);
        assertThat(response.incoming().scheduled().traffic().traces())
                .isEqualTo(Map.of("rootActionType", "SCHEDULED_JOB", "run", RUN.toString()));
    }

    /** The route filter has no method, so a route's stored traces are every method's, as its link lists them. */
    @Test
    void aRoutesStoredTracesCountEveryMethodAsItsLinkLists() {
        app.record(request("get", "GET", "/items", "200"));
        app.record(request("post", "POST", "/items", "201"));

        HttpApiEntry http = app.systems().incoming().http();

        assertThat(http.routeCount()).isEqualTo(2);
        assertThat(http.topRoutes())
                .extracting(
                        RouteEntry::method,
                        route -> route.traffic().calls(),
                        route -> route.traffic().storedTraces())
                .containsExactlyInAnyOrder(tuple("GET", 1L, 2), tuple("POST", 1L, 2));
    }

    private void callFrom(String traceId, String peer) {
        app.answered(RequestCompletedEvents.request(traceId).peerAddress(peer).build());
        app.record(request(traceId));
    }

    @Test
    void callersFollowTheSharedAddressRules() {
        dns.answerEveryOtherAddress("caller.internal");
        int trace = 0;
        for (int caller = 1; caller <= 12; caller++) {
            for (int call = 0; call < caller; call++) {
                callFrom("c" + trace, "10.0.0." + caller);
                trace++;
            }
        }
        app.answered(RequestCompletedEvents.request("external").build());

        await().untilAsserted(() -> assertThat(app.systems().namesPending()).isFalse());
        Callers callers = app.systems().incoming().http().callers();

        assertThat(callers.distinct()).isEqualTo(12);
        assertThat(callers.listed()).hasSize(10);
        assertThat(callers.listed().getFirst().address()).isEqualTo("10.0.0.12");
        assertThat(callers.more()).isEqualTo(2);
        assertThat(callers.moreCalls()).isEqualTo(1 + 2);
        assertThat(callers.externalCalls()).isEqualTo(1);
        // ten listed addresses share the one name, so it names a service and each shows raw
        assertThat(callers.listed()).allSatisfy(row -> {
            assertThat(row.shared()).isTrue();
            assertThat(row.names()).isEmpty();
        });
    }

    @Test
    void namesPendingIsSetWhileAListedAddressResolves() {
        dns.hold().answer("10.0.0.7", "build-agent.internal");
        callFrom("c1", "10.0.0.7");

        SystemsResponse resolving = app.systems();

        assertThat(resolving.namesPending()).isTrue();
        assertThat(resolving.incoming().http().callers().listed())
                .singleElement()
                .satisfies(row -> assertThat(row.namesPending()).isTrue());

        dns.release();

        await().untilAsserted(() -> assertThat(app.systems().namesPending()).isFalse());
        assertThat(app.systems().incoming().http().callers().listed())
                .extracting(CallerRow::names)
                .containsExactly(List.of("build-agent.internal"));
    }

    @Test
    void anEndedRunsCallersComeFromItsStoredRequests() {
        dns.answerEveryOtherAddress("caller.internal");
        callFrom("c1", "10.0.0.7");
        callFrom("c2", "10.0.0.7");
        restart();

        await().untilAsserted(() -> assertThat(
                        app.service.systems(RUN, FIFTEEN_MINUTES).namesPending())
                .isFalse());
        Callers callers =
                app.service.systems(RUN, FIFTEEN_MINUTES).incoming().http().callers();

        assertThat(callers.listed()).singleElement().satisfies(row -> {
            assertThat(row.address()).isEqualTo("10.0.0.7");
            assertThat(row.calls()).isEqualTo(2);
        });
        assertThat(app.systems().incoming().http()).isNull();
    }

    /** What each count's link lists, read through the real listing over the same store and catalogue. */
    private int listed(Map<String, String> link) {
        TraceListings.Builder listing = TraceListings.listing().limit(10_000);
        link.forEach((name, value) -> {
            switch (name) {
                case "system" -> listing.system(value);
                case "failedSystem" -> listing.failedSystem(value);
                case "consumedFrom" -> listing.consumedFrom(value);
                case "failedConsumedFrom" -> listing.failedConsumedFrom(value);
                case "run" -> listing.run(value);
                case "rootActionType" -> listing.rootActionType(value);
                case "route" -> listing.route(value);
                case "outcome" -> listing.outcome(value);
                default -> throw new AssertionError("a link names " + name + ", which this test cannot follow");
            }
        });
        return app.traces().listTraces(listing.build()).traces().size();
    }

    private void assertEveryCountEqualsItsList(SystemsResponse response) {
        List<Traffic> counted = new ArrayList<>();
        response.outgoing().forEach(system -> counted.add(system.traffic()));
        HttpApiEntry http = response.incoming().http();
        if (http != null) {
            counted.add(http.traffic());
            http.topRoutes().forEach(route -> counted.add(route.traffic()));
        }
        response.incoming().brokers().forEach(broker -> counted.add(broker.traffic()));
        if (response.incoming().scheduled() != null) {
            counted.add(response.incoming().scheduled().traffic());
        }
        assertThat(counted)
                .allSatisfy(traffic -> assertThat(listed(traffic.traces()))
                        .as("%s", traffic.traces())
                        .isEqualTo(traffic.storedTraces()));
        assertThat(counted)
                .anySatisfy(traffic -> assertThat(traffic.storedTraces()).isPositive());
    }

    /** Covers an async call, a consumed-only broker and a route that answers two methods. */
    private void recordEveryShape() {
        placeOrder("t1", 2, true);
        app.record(
                statement("async", "async-s1").parent("task").build(),
                Spans.asyncTask("task")
                        .in("async")
                        .parent(rootOf("async"))
                        .tag(AsyncTaskMarker.THREAD_TAG_KEY, "task")
                        .at(5, 100)
                        .build(),
                request("async", "POST", "/orders", "201"));
        app.record(consumed("c1", "orders.placed"));
        app.record(scheduledRun("job"));
        // a pool refill's query, which the listing hides unless asked for every root type
        app.record(
                statement("upkeep", "upkeep-s1").parent("pool-upkeep").build(),
                Spans.jdbcConnection("pool-upkeep").in("upkeep").build());
    }

    @Test
    void everyStoredCountEqualsTheRowsItsLinkListsInTheRunningApp() {
        recordEveryShape();

        assertEveryCountEqualsItsList(app.systems());
    }

    @Test
    void everyStoredCountEqualsTheRowsItsLinkListsInAnEndedRun() {
        recordEveryShape();
        restart();
        placeOrder("t9", 1, false);

        assertEveryCountEqualsItsList(app.service.systems(RUN, FIFTEEN_MINUTES));
        assertEveryCountEqualsItsList(app.systems());
    }
}
