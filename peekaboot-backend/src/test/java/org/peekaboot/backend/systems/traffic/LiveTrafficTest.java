package org.peekaboot.backend.systems.traffic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.span;

import ch.qos.logback.classic.Level;
import io.micrometer.tracing.Span;
import java.time.Duration;
import java.time.Instant;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.DeclaredSystemsReader;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCall.Direction;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.systems.callers.CallerAddress;
import org.peekaboot.backend.testsupport.Latches;
import org.peekaboot.backend.testsupport.MovableClock;
import org.peekaboot.backend.testsupport.RequestCompletedEvents;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.testsupport.LogCapture;

class LiveTrafficTest {

    /** On a slot's edge in every window. */
    private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");

    private static final SystemKey ORDERS = SystemKey.sqlPool("orders-db");
    private static final SystemKey CLUSTER = SystemKey.kafkaCluster("abc");
    private static final SystemKey DECLARED_CLUSTER = SystemKey.kafkaBootstrap("broker:9092");

    private final MovableClock clock = new MovableClock(NOW);

    private LiveTraffic traffic(Supplier<List<DeclaredSystemsReader>> readers) {
        return new LiveTraffic(
                clock,
                new SpanSystems(new MaskingEngine()),
                new DeclaredSystems(readers, () -> null, List::of, List::of, () -> 0));
    }

    private LiveTraffic ready() {
        LiveTraffic traffic = traffic(List::of);
        traffic.markReady();
        return traffic;
    }

    private static SpanData statement(String spanId) {
        return ordersStatement(spanId).build();
    }

    private static Spans.SpanBuilder ordersStatement(String spanId) {
        return span(spanId)
                .parent("root")
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(0, 10)
                .tag("db.system.name", "mysql")
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", "orders-db");
    }

    private static Spans.SpanBuilder request(String status) {
        return span("request")
                .named("http get /persons/{id}")
                .kind(Span.Kind.SERVER)
                .at(0, 30)
                .tag("http.request.method", "GET")
                .tag("http.route", "/persons/{id}")
                .tag("http.response.status_code", status);
    }

    private static Spans.SpanBuilder kafka(Span.Kind kind) {
        return span("message")
                .parent("root")
                .named("orders.placed " + kind.name().toLowerCase(Locale.ROOT))
                .kind(kind)
                .at(0, 4)
                .tag("messaging.system", "kafka")
                .tag("peer.service", "Apache Kafka: abc");
    }

    @Test
    void aCallCountsInEveryWindow() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(statement("s1"));

        for (TrafficWindow window : TrafficWindow.values()) {
            assertThat(traffic.numbers(window))
                    .as(window.wireName())
                    .containsExactly(Map.entry(new TrafficKey.Outgoing(ORDERS), new TrafficNumbers(1, 0, 10L)));
        }
    }

    @Test
    void aCallOlderThanFifteenMinutesLeavesThatWindowOnly() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(statement("s1"));

        clock.advance(Duration.ofMinutes(15).plusSeconds(10));

        assertThat(traffic.numbers(TrafficWindow.LAST_15_MINUTES)).isEmpty();
        assertThat(traffic.numbers(TrafficWindow.LAST_24_HOURS)).containsKey(new TrafficKey.Outgoing(ORDERS));
        assertThat(traffic.numbers(TrafficWindow.RUN)).containsKey(new TrafficKey.Outgoing(ORDERS));
    }

    /** The call is four minutes into its five-minute slot, which leaves the window with its first minute's edge. */
    @Test
    void aCallLeavesTheDayWindowWithItsFiveMinuteSlot() {
        LiveTraffic traffic = ready();
        clock.advance(Duration.ofMinutes(4));
        traffic.spanFinished(statement("s1"));

        clock.set(NOW.plus(Duration.ofHours(24)).minusMillis(1));
        assertThat(traffic.numbers(TrafficWindow.LAST_24_HOURS)).containsKey(new TrafficKey.Outgoing(ORDERS));

        clock.set(NOW.plus(Duration.ofHours(24)));
        assertThat(traffic.numbers(TrafficWindow.LAST_24_HOURS)).isEmpty();
    }

    @Test
    void anIncomingRequestCountsForTheApiAndItsRoute() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(request("200").build());

        assertThat(traffic.numbers(TrafficWindow.RUN))
                .containsOnly(
                        Map.entry(new TrafficKey.HttpApi(), new TrafficNumbers(1, 0, 30L)),
                        Map.entry(new TrafficKey.Route("GET", "/persons/{id}"), new TrafficNumbers(1, 0, 30L)));
    }

    @Test
    void anIncomingFiveHundredIsAnError() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(request("500").build());

        assertThat(traffic.numbers(TrafficWindow.RUN).values())
                .extracting(TrafficNumbers::errors)
                .containsOnly(1L);
    }

    @Test
    void aConsumedMessageCountsForItsBrokerIncoming() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(kafka(Span.Kind.CONSUMER).build());

        assertThat(traffic.numbers(TrafficWindow.RUN)).containsOnlyKeys(new TrafficKey.Consumed(CLUSTER));
    }

    @Test
    void aSentMessageCountsOutgoing() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(kafka(Span.Kind.PRODUCER).build());

        assertThat(traffic.numbers(TrafficWindow.RUN)).containsOnlyKeys(new TrafficKey.Outgoing(CLUSTER));
    }

    /** A scheduled run carries no async marker, so it counts whatever the unknown async-entry status. */
    @Test
    void aScheduledRunCountsAsScheduled() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(span("job")
                .named("report job")
                .at(0, 50)
                .tag("code.namespace", "com.example.Reports")
                .tag("code.function", "nightly")
                .build());

        assertThat(traffic.numbers(TrafficWindow.RUN))
                .containsExactly(Map.entry(new TrafficKey.Scheduled(), new TrafficNumbers(1, 0, 50L)));
    }

    @Test
    void upkeepIsNotTraffic() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(Spans.jdbcConnection("pool-upkeep").build());

        assertThat(traffic.numbers(TrafficWindow.RUN)).isEmpty();
        assertThat(traffic.seen()).isEmpty();
    }

    @Test
    void aStartupSpanBeforeReadyIsCounted() {
        LiveTraffic traffic = traffic(List::of);
        traffic.spanFinished(statement("flyway"));

        assertThat(traffic.numbers(TrafficWindow.RUN)).isEmpty();

        traffic.markReady();

        assertThat(traffic.numbers(TrafficWindow.RUN)).containsOnlyKeys(new TrafficKey.Outgoing(ORDERS));
    }

    /** A reader looks at beans, which a span thread must not create while the context refreshes. */
    @Test
    void nothingIsReadBeforeReady() {
        AtomicInteger reads = new AtomicInteger();
        LiveTraffic traffic = traffic(() -> {
            reads.incrementAndGet();
            return List.of();
        });

        traffic.spanFinished(statement("flyway"));

        assertThat(reads).hasValue(0);
    }

    /** The first read walks every property and resolves beans, so it belongs on the ready thread. */
    @Test
    void theConfigurationIsReadWhenTheAppIsReadyWithNoSpanHeld() {
        List<Thread> readers = new ArrayList<>();
        LiveTraffic traffic = traffic(() -> {
            readers.add(Thread.currentThread());
            return List.of();
        });

        traffic.markReady();

        assertThat(readers).containsExactly(Thread.currentThread());
    }

    /** With one declared cluster a Kafka span belongs to it, which only the configuration read at ready says. */
    @Test
    void startupSpansAreNamedWithTheConfiguration() {
        DeclaredSystem cluster =
                new DeclaredSystem(DECLARED_CLUSTER, SystemDetails.empty().withProduct("Kafka"));
        LiveTraffic traffic = traffic(() -> List.of(() -> List.of(cluster)));
        traffic.spanFinished(kafka(Span.Kind.PRODUCER).build());

        traffic.markReady();

        assertThat(traffic.numbers(TrafficWindow.RUN)).containsOnlyKeys(new TrafficKey.Outgoing(DECLARED_CLUSTER));
    }

    @Test
    void aStartupSpanCountsInTheSlotItFinishedIn() {
        LiveTraffic traffic = traffic(List::of);
        traffic.spanFinished(statement("flyway"));
        clock.advance(Duration.ofMinutes(15).plusSeconds(10));

        traffic.markReady();

        assertThat(traffic.numbers(TrafficWindow.LAST_15_MINUTES)).isEmpty();
        assertThat(traffic.numbers(TrafficWindow.RUN)).containsOnlyKeys(new TrafficKey.Outgoing(ORDERS));
    }

    @Test
    void startupSpansPastTheCapacityAreDroppedAndReported() {
        LiveTraffic traffic = traffic(List::of);
        for (int i = 0; i < LiveTraffic.STARTUP_CAPACITY + 2; i++) {
            traffic.spanFinished(statement("s" + i));
        }

        try (LogCapture capture = LogCapture.attach(LiveTraffic.class)) {
            traffic.markReady();

            assertThat(capture.appender().list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Peekaboot systems: 2 spans finished before the app was ready, past the "
                                + LiveTraffic.STARTUP_CAPACITY + " kept, and are not counted");
            });
        }
        assertThat(traffic.numbers(TrafficWindow.RUN)
                        .get(new TrafficKey.Outgoing(ORDERS))
                        .calls())
                .isEqualTo(LiveTraffic.STARTUP_CAPACITY);
    }

    /** The ready event must never fail the app's start over a span it held. */
    @Test
    void aHeldSpanThatCannotBeCountedIsReportedAndTheReadyEventGoesOn() {
        LiveTraffic traffic = traffic(List::of);
        AtomicBoolean unreadable = new AtomicBoolean();
        SpanData flyway = statement("flyway");
        traffic.spanFinished(new SpanData(
                flyway.traceId(),
                flyway.spanId(),
                flyway.parentId(),
                flyway.remoteParent(),
                flyway.name(),
                flyway.kind(),
                flyway.startTime(),
                flyway.endTime(),
                new TagsUnreadableOnceArmed(flyway.tags(), unreadable),
                flyway.events(),
                flyway.exception(),
                flyway.creationOrder()));

        unreadable.set(true);

        try (LogCapture capture = LogCapture.attach(LiveTraffic.class)) {
            traffic.markReady();

            assertThat(capture.appender().list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Peekaboot systems: could not count 1 spans that finished before the app was"
                                + " ready (java.lang.IllegalStateException: no tags)");
            });
        }
    }

    /** A span finishing while the ready thread reads the configuration is held and counted with the rest. */
    @Test
    void aSpanFinishingWhileTheHeldOnesAreCountedIsCountedToo() throws InterruptedException {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        LiveTraffic traffic = traffic(() -> {
            reading.countDown();
            Latches.awaitQuietly(release);
            return List.of();
        });
        traffic.spanFinished(statement("flyway"));
        Thread readyThread = Thread.ofPlatform().start(traffic::markReady);
        Latches.awaitQuietly(reading);

        Thread late = Thread.ofPlatform().start(() -> traffic.spanFinished(statement("late")));
        assertThat(late.join(Duration.ofSeconds(10)))
                .as("the late span waits for nothing")
                .isTrue();
        release.countDown();
        readyThread.join();

        assertThat(traffic.numbers(TrafficWindow.RUN)
                        .get(new TrafficKey.Outgoing(ORDERS))
                        .calls())
                .isEqualTo(2);
    }

    @Test
    void callsFromManyThreadsAreEachCountedOnce() throws InterruptedException {
        int threads = 8;
        int callsEach = 5_000;
        LiveTraffic traffic = ready();
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> senders = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            senders.add(Thread.ofPlatform().daemon().start(() -> {
                Latches.awaitQuietly(start);
                for (int i = 0; i < callsEach; i++) {
                    traffic.spanFinished(statement("s" + i));
                }
            }));
        }

        start.countDown();
        for (Thread sender : senders) {
            assertThat(sender.join(Duration.ofSeconds(30)))
                    .as("sender %s finished", sender)
                    .isTrue();
        }

        assertThat(traffic.numbers(TrafficWindow.LAST_15_MINUTES).get(new TrafficKey.Outgoing(ORDERS)))
                .isEqualTo(new TrafficNumbers((long) threads * callsEach, 0, 10L));
    }

    @Test
    void seenSystemsOutliveEveryWindow() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(statement("s1"));

        clock.advance(Duration.ofHours(25));

        assertThat(traffic.numbers(TrafficWindow.LAST_24_HOURS)).isEmpty();
        assertThat(traffic.seen()).containsKey(ORDERS);
    }

    /** A connection span is no call, but a span row still names the system it belongs to. */
    @Test
    void aSpanThatIsNoCallStillNamesItsSystem() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(Spans.jdbcConnection("connection")
                .parent("root")
                .tag("jdbc.datasource.pool", "orders-db")
                .build());

        assertThat(traffic.numbers(TrafficWindow.RUN)).isEmpty();
        assertThat(traffic.seen()).containsOnlyKeys(ORDERS);
    }

    /** The later span names no database; the one before it did, and what it said stays. */
    @Test
    void aSystemSeenTwiceKeepsWhatEachSpanSaid() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(span("s1")
                .parent("root")
                .kind(Span.Kind.CLIENT)
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", "orders-db")
                .tag("db.namespace", "orders")
                .build());
        traffic.spanFinished(statement("s2"));

        assertThat(traffic.seen().get(ORDERS).database()).isEqualTo("orders");
        assertThat(traffic.seen().get(ORDERS).product()).isEqualTo("MySQL");
    }

    @Test
    void topicsAreKeptPerSystemWithTheirDirection() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(kafka(Span.Kind.PRODUCER)
                .tag("messaging.destination.name", "orders.placed")
                .build());
        traffic.spanFinished(kafka(Span.Kind.CONSUMER)
                .tag("messaging.source.name", "orders.placed")
                .build());

        assertThat(traffic.topics())
                .containsExactly(Map.entry(
                        CLUSTER,
                        Set.of(
                                new Topic("orders.placed", Direction.SEND),
                                new Topic("orders.placed", Direction.RECEIVE))));
    }

    @Test
    void aCompletedRequestCountsForItsCaller() {
        LiveTraffic traffic = traffic(List::of);

        traffic.requestCompleted(RequestCompletedEvents.request("t1")
                .peerAddress("10.0.0.2")
                .forwardedFor("198.51.100.4")
                .build());
        traffic.requestCompleted(
                RequestCompletedEvents.request("t2").peerAddress("10.0.0.2").build());
        traffic.requestCompleted(
                RequestCompletedEvents.request("t3").peerAddress("10.0.0.2").build());
        traffic.requestCompleted(RequestCompletedEvents.request("t4").build());
        clock.advance(Duration.ofMinutes(20));

        assertThat(traffic.callers(TrafficWindow.LAST_15_MINUTES)).isEmpty();
        assertThat(traffic.callers(TrafficWindow.RUN))
                .containsOnly(
                        Map.entry(new CallerAddress("198.51.100.4", "10.0.0.2"), 1L),
                        Map.entry(new CallerAddress("10.0.0.2", null), 2L),
                        Map.entry(CallerAddress.EXTERNAL, 1L));
    }

    /** A health probe's statements finish before its excluded request, whose discard then takes them back. */
    @Test
    void aDiscardedTraceTakesBackTheCallsErrorsAndDurationsItsSpansCounted() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(ordersStatement("app").in("app").build());
        traffic.spanFinished(ordersStatement("probe-1").in("probe").at(0, 900).build());
        traffic.spanFinished(ordersStatement("probe-2")
                .in("probe")
                .exception("java.sql.SQLException", "down")
                .build());

        traffic.traceDiscarded("probe");

        // the 10 ms call reads as its bucket's bound of 11 ms, since the longest call stays after a removal
        for (TrafficWindow window : TrafficWindow.values()) {
            assertThat(traffic.numbers(window))
                    .as(window.wireName())
                    .containsExactly(Map.entry(new TrafficKey.Outgoing(ORDERS), new TrafficNumbers(1, 0, 11L)));
        }
    }

    @Test
    void aDiscardedTraceThatCountedNothingTakesNothingBack() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(ordersStatement("app").in("app").build());

        traffic.traceDiscarded("probe");

        assertThat(traffic.numbers(TrafficWindow.RUN))
                .containsExactly(Map.entry(new TrafficKey.Outgoing(ORDERS), new TrafficNumbers(1, 0, 10L)));
    }

    /** Its root reached the counters, so the request was kept. Nothing of the trace is taken back after that. */
    @Test
    void aTraceWhoseRootWasKeptKeepsItsCalls() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(ordersStatement("s1").in("kept").build());
        traffic.spanFinished(request("200").in("kept").build());
        traffic.spanFinished(ordersStatement("s2").in("continued").build());
        traffic.spanFinished(
                request("200").in("continued").remoteParent("caller").build());

        traffic.traceDiscarded("kept");
        traffic.traceDiscarded("continued");

        assertThat(traffic.numbers(TrafficWindow.RUN)
                        .get(new TrafficKey.Outgoing(ORDERS))
                        .calls())
                .isEqualTo(2);
    }

    /** The probe's 15-minute slot was reused by a later call, which the discard leaves alone. */
    @Test
    void aDiscardAfterItsSlotWasReusedLeavesTheNewerCall() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(ordersStatement("probe").in("probe").build());
        clock.advance(Duration.ofMinutes(15));
        traffic.spanFinished(ordersStatement("app").in("app").build());

        traffic.traceDiscarded("probe");

        assertThat(traffic.numbers(TrafficWindow.LAST_15_MINUTES))
                .containsExactly(Map.entry(new TrafficKey.Outgoing(ORDERS), new TrafficNumbers(1, 0, 10L)));
        assertThat(traffic.numbers(TrafficWindow.RUN)
                        .get(new TrafficKey.Outgoing(ORDERS))
                        .calls())
                .isEqualTo(1);
    }

    @Test
    void aSystemOnlyADiscardedTraceNamedIsNoLongerSeen() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(ordersStatement("probe").in("probe").build());

        traffic.traceDiscarded("probe");

        assertThat(traffic.seen()).isEmpty();
    }

    @Test
    void aSystemAKeptTraceNamedTooStaysSeen() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(ordersStatement("probe").in("probe").build());
        traffic.spanFinished(ordersStatement("app").in("app").build());

        traffic.traceDiscarded("probe");

        assertThat(traffic.seen()).containsOnlyKeys(ORDERS);
    }

    /** Two health checks overlap, as a compose healthcheck and a Kubernetes probe can, and both are discarded. */
    @Test
    void aSystemOnlyOverlappingDiscardedTracesNamedIsNoLongerSeen() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(ordersStatement("probe-1").in("probe-1").build());
        traffic.spanFinished(ordersStatement("probe-2").in("probe-2").build());

        traffic.traceDiscarded("probe-1");
        traffic.traceDiscarded("probe-2");

        assertThat(traffic.seen()).isEmpty();
    }

    /** A startup probe runs before the app is ready, while its spans are still held. */
    @Test
    void aHeldSpanOfADiscardedTraceIsNeverCounted() {
        LiveTraffic traffic = traffic(List::of);
        traffic.spanFinished(ordersStatement("probe").in("probe").build());
        traffic.spanFinished(ordersStatement("flyway").in("startup").build());

        traffic.traceDiscarded("probe");
        traffic.markReady();

        assertThat(traffic.numbers(TrafficWindow.RUN)
                        .get(new TrafficKey.Outgoing(ORDERS))
                        .calls())
                .isEqualTo(1);
    }

    /** Past the open-call bound the oldest trace's calls stay counted. A kept trace names the pool first. */
    @Test
    void pastTheUndoCapacityTheOldestTraceKeepsItsCalls() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(ordersStatement("kept").in("kept").build());
        traffic.spanFinished(request("200").in("kept").build());
        traffic.spanFinished(ordersStatement("oldest").in("oldest").build());
        for (int i = 0; i < LiveTraffic.UNDO_CAPACITY; i++) {
            traffic.spanFinished(ordersStatement("s" + i).in("trace-" + i).build());
        }

        traffic.traceDiscarded("oldest");
        traffic.traceDiscarded("trace-0");

        assertThat(traffic.numbers(TrafficWindow.RUN)
                        .get(new TrafficKey.Outgoing(ORDERS))
                        .calls())
                .isEqualTo(LiveTraffic.UNDO_CAPACITY + 1);
    }

    /** Traces that only name a system count toward the bound too, and the oldest one closing keeps the system. */
    @Test
    void pastTheUndoCapacityTheOldestTraceKeepsTheSystemItNamed() {
        LiveTraffic traffic = ready();
        for (int i = 0; i <= LiveTraffic.UNDO_CAPACITY; i++) {
            traffic.spanFinished(Spans.jdbcConnection("connection-" + i)
                    .in("trace-" + i)
                    .parent("root")
                    .tag("jdbc.datasource.pool", "orders-db")
                    .build());
        }

        for (int i = 0; i <= LiveTraffic.UNDO_CAPACITY; i++) {
            traffic.traceDiscarded("trace-" + i);
        }

        assertThat(traffic.seen()).containsOnlyKeys(ORDERS);
    }

    private static SpanData statementOn(String spanId, String pool) {
        return span(spanId)
                .parent("root")
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(0, 10)
                .tag("db.system.name", "mysql")
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", pool)
                .build();
    }

    @Test
    void systemsPastTheCapAreNeitherSeenNorCounted() {
        LiveTraffic traffic = ready();
        for (int i = 0; i < LiveTraffic.MAX_SYSTEMS; i++) {
            traffic.spanFinished(statementOn("s" + i, "tenant-" + i));
        }

        try (LogCapture log = LogCapture.attach(LiveTraffic.class)) {
            traffic.spanFinished(statementOn("over1", "one-too-many"));
            traffic.spanFinished(statementOn("over2", "another"));
            traffic.spanFinished(statementOn("again", "tenant-0"));

            assertThat(traffic.seen()).hasSize(LiveTraffic.MAX_SYSTEMS).doesNotContainKey(SystemKey.sqlPool("another"));
            assertThat(traffic.numbers(TrafficWindow.RUN))
                    .hasSize(LiveTraffic.MAX_SYSTEMS)
                    .doesNotContainKey(new TrafficKey.Outgoing(SystemKey.sqlPool("one-too-many")));
            assertThat(traffic.numbers(TrafficWindow.RUN)
                            .get(new TrafficKey.Outgoing(SystemKey.sqlPool("tenant-0")))
                            .calls())
                    .as("a system already kept still counts")
                    .isEqualTo(2);
            assertThat(log.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Peekaboot systems: this run named more than 256 systems; the rest are not kept");
            });
        }
    }

    @Test
    void topicsPastTheCapAreNotKept() {
        LiveTraffic traffic = ready();
        for (int i = 0; i < LiveTraffic.MAX_TOPICS_PER_BROKER; i++) {
            traffic.spanFinished(kafka(Span.Kind.PRODUCER)
                    .tag("messaging.destination.name", "topic-" + i)
                    .build());
        }

        try (LogCapture log = LogCapture.attach(LiveTraffic.class)) {
            traffic.spanFinished(kafka(Span.Kind.PRODUCER)
                    .tag("messaging.destination.name", "one-too-many")
                    .build());
            traffic.spanFinished(kafka(Span.Kind.PRODUCER)
                    .tag("messaging.destination.name", "another")
                    .build());
            traffic.spanFinished(kafka(Span.Kind.PRODUCER)
                    .tag("messaging.destination.name", "topic-0")
                    .build());

            assertThat(traffic.topics().get(CLUSTER))
                    .hasSize(LiveTraffic.MAX_TOPICS_PER_BROKER)
                    .doesNotContain(new Topic("one-too-many", Direction.SEND));
            assertThat(traffic.numbers(TrafficWindow.RUN)
                            .get(new TrafficKey.Outgoing(CLUSTER))
                            .calls())
                    .as("every send still counts")
                    .isEqualTo(LiveTraffic.MAX_TOPICS_PER_BROKER + 3);
            assertThat(log.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Peekaboot systems: this run named more than 100 topics per broker;"
                                + " the rest are not kept");
            });
        }
    }

    @Test
    void aReaderThatThrowsDoesNotStopTheCounting() {
        DeclaredSystemsReader failing = () -> {
            throw new IllegalStateException("no connection details");
        };
        LiveTraffic traffic = traffic(() -> List.of(failing));

        try (LogCapture log = LogCapture.attach(DeclaredSystems.class)) {
            traffic.markReady();
            traffic.spanFinished(statement("s1"));
            traffic.spanFinished(statement("s2"));

            assertThat(traffic.numbers(TrafficWindow.RUN).get(new TrafficKey.Outgoing(ORDERS)))
                    .isEqualTo(new TrafficNumbers(2, 0, 10L));
            assertThat(log.events()).hasSize(1);
        }
    }

    /** Tags that read as they were until armed, then fail as a span whose tags cannot be read does. */
    private static final class TagsUnreadableOnceArmed extends AbstractMap<String, String> {

        private final Map<String, String> tags;
        private final AtomicBoolean armed;

        private TagsUnreadableOnceArmed(Map<String, String> tags, AtomicBoolean armed) {
            this.tags = tags;
            this.armed = armed;
        }

        @Override
        public Set<Entry<String, String>> entrySet() {
            if (armed.get()) {
                throw new IllegalStateException("no tags");
            }
            return tags.entrySet();
        }
    }
}
