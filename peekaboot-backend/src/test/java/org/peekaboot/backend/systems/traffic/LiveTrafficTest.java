package org.peekaboot.backend.systems.traffic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.span;

import ch.qos.logback.classic.Level;
import io.micrometer.tracing.Span;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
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
import org.peekaboot.backend.testsupport.Latches;
import org.peekaboot.backend.testsupport.MovableClock;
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
        return span(spanId)
                .parent("root")
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(0, 10)
                .tag("db.system.name", "mysql")
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", "orders-db")
                .build();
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

    @Test
    void anIncomingRequestCountsForTheApiAndItsRoute() {
        LiveTraffic traffic = ready();

        traffic.spanFinished(request("200").build());

        assertThat(traffic.numbers(TrafficWindow.RUN))
                .containsOnly(
                        Map.entry(new TrafficKey.HttpApi(), new TrafficNumbers(1, 0, 30L)),
                        Map.entry(new TrafficKey.Route("GET", "/persons/{id}"), new TrafficNumbers(1, 0, 30L)));
        assertThat(traffic.routesIn(TrafficWindow.RUN)).containsExactly("/persons/{id}");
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
        LiveTraffic traffic = traffic(() -> {
            throw new IllegalStateException("no beans");
        });
        traffic.spanFinished(statement("flyway"));

        try (LogCapture capture = LogCapture.attach(LiveTraffic.class)) {
            traffic.markReady();

            assertThat(capture.appender().list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Peekaboot systems: could not count 1 spans that finished before the app was"
                                + " ready (java.lang.IllegalStateException: no beans)");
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
            senders.add(Thread.ofPlatform().start(() -> {
                Latches.awaitQuietly(start);
                for (int i = 0; i < callsEach; i++) {
                    traffic.spanFinished(statement("s" + i));
                }
            }));
        }

        start.countDown();
        for (Thread sender : senders) {
            sender.join();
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
    void routesInListsOnlyTheRoutesOfTheWindow() {
        LiveTraffic traffic = ready();
        traffic.spanFinished(request("200").tag("http.route", "/old").build());
        clock.advance(Duration.ofMinutes(20));

        traffic.spanFinished(request("200").build());

        assertThat(traffic.routesIn(TrafficWindow.LAST_15_MINUTES)).containsExactly("/persons/{id}");
        assertThat(traffic.routesIn(TrafficWindow.RUN)).containsExactlyInAnyOrder("/persons/{id}", "/old");
    }
}
