package org.peekaboot.backend.systems.traffic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemConfiguration;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.tracing.event.SpanData;

class TrafficEntriesTest {

    private static final SystemKey ORDERS = SystemKey.sqlPool("orders-db");

    private final SpanSystems spans = new SpanSystems(new MaskingEngine());

    private List<TrafficEntries.Classified> of(SpanData span, boolean asyncEntry) {
        return TrafficEntries.of(span, asyncEntry, SystemConfiguration.NONE, spans);
    }

    private static Spans.SpanBuilder connection() {
        return Spans.jdbcConnection("connection").parent("root").tag("jdbc.datasource.pool", "orders-db");
    }

    @Test
    void aStatementIsAnOutgoingCallCarryingItsSystem() {
        SpanData statement = span("s1")
                .parent("root")
                .kind(Span.Kind.CLIENT)
                .at(0, 7)
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", "orders-db")
                .build();

        assertThat(of(statement, false)).singleElement().satisfies(entry -> {
            assertThat(entry.key()).isEqualTo(new TrafficKey.Outgoing(ORDERS));
            assertThat(entry.failed()).isFalse();
            assertThat(entry.durationMs()).isEqualTo(7);
            assertThat(entry.call()).isNotNull();
            assertThat(entry.call().key()).isEqualTo(ORDERS);
        });
    }

    @Test
    void aConnectionIsNoCall() {
        assertThat(of(connection().build(), false)).isEmpty();
    }

    /** A refused connection is a failed call to its data source. */
    @Test
    void aFailedConnectionIsAFailedCall() {
        SpanData refused =
                connection().exception("java.sql.SQLException", "refused").build();

        assertThat(of(refused, false)).singleElement().satisfies(entry -> {
            assertThat(entry.key()).isEqualTo(new TrafficKey.Outgoing(ORDERS));
            assertThat(entry.failed()).isTrue();
        });
    }

    /** Spring writes a placeholder word where no pattern matched, which names no route. */
    @Test
    void anIncomingRequestWithoutARouteCountsForTheApiAlone() {
        SpanData unmatched = span("request")
                .kind(Span.Kind.SERVER)
                .tag("http.request.method", "GET")
                .tag("http.route", "NOT_FOUND")
                .build();

        assertThat(of(unmatched, false))
                .extracting(TrafficEntries.Classified::key)
                .containsExactly(new TrafficKey.HttpApi());
    }

    @Test
    void anIncomingRpcCallIsNoHttpApiCall() {
        SpanData rpc = span("rpc")
                .kind(Span.Kind.SERVER)
                .tag("rpc.system", "grpc")
                .tag("rpc.method", "Get")
                .build();

        assertThat(of(rpc, false)).isEmpty();
    }

    @Test
    void anAsyncEntryCountsAsAnyOtherSpan() {
        SpanData statement = span("s1")
                .parent("root")
                .kind(Span.Kind.CLIENT)
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", "orders-db")
                .build();

        assertThat(of(statement, true)).isEqualTo(of(statement, false));
    }

    @Test
    void appCodeIsNoTraffic() {
        assertThat(of(span("service").parent("root").named("OrderService.place").build(), false))
                .isEmpty();
    }

    /**
     * Below a root the scheduled-task tag pair marks method instrumentation such as {@code @WithSpan}, also on the
     * span an async task starts with, which is background work as a scheduled run is.
     */
    @Test
    void scheduledTaskTagsBelowARootAreNoScheduledRun() {
        SpanData method = span("method")
                .parent("root")
                .tag("code.namespace", "com.example.Reports")
                .tag("code.function", "nightly")
                .build();

        assertThat(of(method, true)).isEmpty();
    }
}
