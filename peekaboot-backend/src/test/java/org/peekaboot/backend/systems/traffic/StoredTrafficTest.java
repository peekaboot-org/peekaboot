package org.peekaboot.backend.systems.traffic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCall.Direction;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.SystemConfiguration;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.systems.traffic.StoredTraffic.StoredNumbers;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.backend.tracing.tags.AsyncTaskMarker;

class StoredTrafficTest {

    private static final SystemKey ORDERS = SystemKey.sqlPool("orders-db");
    private static final SystemKey CLUSTER = SystemKey.kafkaCluster("abc");

    private final InMemoryTraceStore store = TraceStores.withDefaults();

    private StoredTraffic counted() {
        return StoredTraffic.of(store.storedTraces(), SystemConfiguration.NONE, new SpanSystems(new MaskingEngine()));
    }

    private static Spans.SpanBuilder request(String traceId, String route) {
        return span("request-" + traceId)
                .in(traceId)
                .named("http get " + route)
                .kind(Span.Kind.SERVER)
                .at(0, 40)
                .tag("http.request.method", "GET")
                .tag("http.route", route)
                .tag("http.response.status_code", "200");
    }

    private static Spans.SpanBuilder statement(String traceId, String spanId, String parentId) {
        return span(spanId)
                .in(traceId)
                .parent(parentId)
                .kind(Span.Kind.CLIENT)
                .at(1, 10)
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", "orders-db");
    }

    private static Spans.SpanBuilder kafka(String traceId, String spanId, Span.Kind kind) {
        return span(spanId)
                .in(traceId)
                .kind(kind)
                .at(1, 4)
                .tag("messaging.system", "kafka")
                .tag("peer.service", "Apache Kafka: abc");
    }

    private static SpanData asyncTask(String traceId, String spanId, String parentId) {
        return Spans.asyncTask(spanId)
                .in(traceId)
                .parent(parentId)
                .tag(AsyncTaskMarker.THREAD_TAG_KEY, spanId)
                .at(5, 100)
                .build();
    }

    private void storeRequestWithStatements(String traceId, int statements) {
        for (int i = 0; i < statements; i++) {
            store.addSpan(
                    statement(traceId, traceId + "-s" + i, "request-" + traceId).build());
        }
        store.addSpan(request(traceId, "/orders").build());
    }

    @Test
    void storedNumbersCountTracesHoldingACall() {
        storeRequestWithStatements("t1", 2);
        storeRequestWithStatements("t2", 1);

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(ORDERS)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(3, 0, 10L), 2));
    }

    /** The trace's row and its async row both hold the call, and the listing shows both. */
    @Test
    void aCallInAnAsyncSubtreeCountsForEveryRowThatHoldsIt() {
        store.addSpan(statement("t1", "s1", "task").build());
        store.addSpan(asyncTask("t1", "task", "request-t1"));
        store.addSpan(request("t1", "/orders").build());

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(ORDERS)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 0, 10L), 2));
    }

    /** The async task's row holds only the task's spans, and the call was the request's own. */
    @Test
    void aCallOutsideAnAsyncSubtreeIsNotItsRows() {
        store.addSpan(statement("t1", "s1", "request-t1").build());
        store.addSpan(asyncTask("t1", "task", "request-t1"));
        store.addSpan(request("t1", "/orders").build());

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(ORDERS)).traces())
                .isEqualTo(1);
    }

    /** The request's own row is not listed while its root has not arrived; its calls happened all the same. */
    @Test
    void aFragmentsCallsCountButItIsNoRow() {
        store.addSpan(statement("t1", "s1", "request-t1").build());

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(ORDERS)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 0, 10L), 0));
    }

    @Test
    void anAsyncRowOfAFragmentIsListedAndCounts() {
        store.addSpan(statement("t1", "s1", "task").build());
        store.addSpan(asyncTask("t1", "task", "request-t1"));

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(ORDERS)).traces())
                .isEqualTo(1);
    }

    /** {@code system=} lists a row holding a call to the system either way, so the outgoing count is both rows. */
    @Test
    void aRowCountsForItsBrokerWhicheverWayTheMessageWent() {
        storeSendAndReceive();

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(CLUSTER)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 0, 4L), 2));
    }

    /** A row that only sent is not the broker's consumed row, whatever its root is. */
    @Test
    void consumedCountsOnlyRowsHoldingAConsumerSpan() {
        storeSendAndReceive();

        assertThat(counted().numbers().get(new TrafficKey.Consumed(CLUSTER)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 0, 4L), 1));
    }

    /** The consumer span joins the producer's trace, whose root is the request, so the row is not consumer-rooted. */
    @Test
    void aRequestThatSendsAndReceivesCountsOnceEachWay() {
        store.addSpan(request("t1", "/orders").build());
        store.addSpan(
                kafka("t1", "send", Span.Kind.PRODUCER).parent("request-t1").build());
        store.addSpan(
                kafka("t1", "receive", Span.Kind.CONSUMER).parent("request-t1").build());

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(CLUSTER)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 0, 4L), 1));
        assertThat(counted().numbers().get(new TrafficKey.Consumed(CLUSTER)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 0, 4L), 1));
    }

    @Test
    void aProducerOnlyRequestIsNotConsumed() {
        store.addSpan(request("t1", "/orders").build());
        store.addSpan(
                kafka("t1", "send", Span.Kind.PRODUCER).parent("request-t1").build());

        assertThat(counted().numbers()).doesNotContainKey(new TrafficKey.Consumed(CLUSTER));
    }

    @Test
    void aFailedConsumerInARequestsTraceCountsAsFailed() {
        store.addSpan(request("t1", "/orders").build());
        store.addSpan(kafka("t1", "receive", Span.Kind.CONSUMER)
                .parent("request-t1")
                .exception("org.apache.kafka.common.KafkaException", "poison")
                .build());

        assertThat(counted().numbers().get(new TrafficKey.Consumed(CLUSTER)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 1, 4L), 1));
    }

    @Test
    void aConsumedRowWithAFailedCallCountsAsFailed() {
        storeSendAndReceive();
        store.addSpan(kafka("t3", "rejected", Span.Kind.CONSUMER)
                .exception("org.apache.kafka.common.KafkaException", "poison")
                .build());

        assertThat(counted().numbers().get(new TrafficKey.Consumed(CLUSTER)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(2, 1, 4L), 2));
    }

    private void storeSendAndReceive() {
        store.addSpan(
                kafka("t1", "send", Span.Kind.PRODUCER).parent("request-t1").build());
        store.addSpan(request("t1", "/orders").build());
        store.addSpan(kafka("t2", "receive", Span.Kind.CONSUMER).build());
    }

    /**
     * The app called its own {@code /internal}: two requests, one row. The request filters read the row's root,
     * so the row lists under {@code /orders} alone.
     */
    @Test
    void incomingKeysCountTheRowByItsRoot() {
        store.addSpan(span("inner")
                .in("t1")
                .remoteParent("client")
                .kind(Span.Kind.SERVER)
                .at(2, 5)
                .tag("http.request.method", "GET")
                .tag("http.route", "/internal")
                .build());
        store.addSpan(span("client")
                .in("t1")
                .parent("request-t1")
                .kind(Span.Kind.CLIENT)
                .at(1, 8)
                .tag("http.url", "http://localhost:8080/internal")
                .build());
        store.addSpan(request("t1", "/orders").build());

        Map<TrafficKey, StoredNumbers> numbers = counted().numbers();

        assertThat(numbers.get(new TrafficKey.HttpApi()))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(2, 0, 40L), 1));
        assertThat(numbers.get(new TrafficKey.Route("GET", "/orders")).traces()).isEqualTo(1);
        assertThat(numbers.get(new TrafficKey.Route("GET", "/internal")))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 0, 5L), 0));
    }

    @Test
    void aScheduledRunCountsItsRow() {
        store.addSpan(span("job")
                .in("t1")
                .at(0, 50)
                .tag("code.namespace", "com.example.Reports")
                .tag("code.function", "nightly")
                .build());

        assertThat(counted().numbers())
                .containsExactly(
                        Map.entry(new TrafficKey.Scheduled(), new StoredNumbers(new TrafficNumbers(1, 0, 50L), 1)));
    }

    @Test
    void upkeepIsNotTraffic() {
        store.addSpan(Spans.jdbcConnection("pool-upkeep").in("t1").build());

        assertThat(counted().numbers()).isEmpty();
    }

    /**
     * The listing hides upkeep rows unless asked for every root type, and no link asks, so such a row is no stored
     * trace. Its call still counts, as the live counters count it.
     */
    @Test
    void anUpkeepRowIsNoStoredTraceOfTheSystemItCalls() {
        store.addSpan(statement("t1", "s1", "pool-upkeep").build());
        store.addSpan(Spans.jdbcConnection("pool-upkeep").in("t1").build());
        storeRequestWithStatements("t2", 1);

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(ORDERS)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(2, 0, 10L), 1));
    }

    @Test
    void topicsComeWithTheirDirection() {
        store.addSpan(kafka("t1", "send", Span.Kind.PRODUCER)
                .parent("request-t1")
                .tag("messaging.destination.name", "orders.placed")
                .build());
        store.addSpan(request("t1", "/orders").build());

        assertThat(counted().topics())
                .containsExactly(Map.entry(CLUSTER, Set.of(new Topic("orders.placed", Direction.SEND))));
    }

    /** The system filter lists a row that only received from the broker, so the broker's outgoing count holds it. */
    @Test
    void aBrokerOnlyConsumedFromCountsItsConsumersOnItsOutgoingRow() {
        store.addSpan(kafka("t1", "consume", Span.Kind.CONSUMER).build());

        assertThat(counted().numbers().get(new TrafficKey.Outgoing(CLUSTER)))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(0, 0, null), 1));
    }

    /** The route filter reads no method, so a route's rows are those of every method. */
    @Test
    void aRoutesRowsAreThoseOfEveryMethod() {
        store.addSpan(request("t1", "/orders").build());
        store.addSpan(
                request("t2", "/orders").tag("http.request.method", "POST").build());

        assertThat(counted().numbers().get(new TrafficKey.Route("GET", "/orders")))
                .isEqualTo(new StoredNumbers(new TrafficNumbers(1, 0, 40L), 2));
        assertThat(counted()
                        .numbers()
                        .get(new TrafficKey.Route("POST", "/orders"))
                        .traces())
                .isEqualTo(2);
    }
}
