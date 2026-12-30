package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.event.SpanData;

class SpanLabelsTest {

    private static final Instant START = Instant.parse("2026-12-30T10:00:00Z");

    private static final String JWT = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"
            + ".eyJzdWIiOiIxMjM0NTY3ODkwIiwibmFtZSI6IkpvaG4gRG9lIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c";

    private final SpanLabels labels = new SpanLabels(new MaskingEngine());

    private static SpanData span(String name, Map<String, String> tags) {
        return new SpanData("t", "s", null, false, name, Span.Kind.SERVER, START, START, tags, List.of(), null, 1);
    }

    private String label(String name, CallType type, Map<String, String> tags) {
        return labels.of(span(name, tags), type);
    }

    @Test
    void anIncomingMicrometerSpanReadsHttpMethodRoute() {
        assertThat(label("http get /persons/{id}", CallType.INCOMING, Map.of("method", "GET", "uri", "/persons/{id}")))
                .isEqualTo("http GET /persons/{id}");
    }

    @Test
    void anIncomingOpenTelemetrySpanReadsTheSame() {
        assertThat(label(
                        "GET /persons",
                        CallType.INCOMING,
                        Map.of("http.request.method", "GET", "http.route", "/persons")))
                .isEqualTo("http GET /persons");
    }

    @Test
    void anIncomingSpanWithoutRouteFallsBackToThePath() {
        assertThat(label(
                        "GET", CallType.INCOMING, Map.of("http.request.method", "GET", "url.path", "/reset?token=abc")))
                .isEqualTo("http GET /reset");
    }

    /** A token in a path segment, such as a reset link's, is what the fallback path must not show. */
    @Test
    void theFallbackPathIsMasked() {
        assertThat(label("GET", CallType.INCOMING, Map.of("http.request.method", "GET", "url.path", "/reset/" + JWT)))
                .isEqualTo("http GET /reset/" + MaskingEngine.MASK_LITERAL);
    }

    @Test
    void anIncomingSpanWithoutRouteOrPathReadsMethodOnly() {
        assertThat(label("GET", CallType.INCOMING, Map.of("http.request.method", "GET")))
                .isEqualTo("http GET");
    }

    @Test
    void theMethodComesFromTheNameWhenNoTagHasIt() {
        assertThat(label("http post", CallType.OUTGOING, Map.of("http.url", "https://pay.example/charge")))
                .isEqualTo("http POST");
    }

    @Test
    void aMethodTagInLowerCaseReadsUpperCase() {
        assertThat(label("http", CallType.OUTGOING, Map.of("http.request.method", "post")))
                .isEqualTo("http POST");
    }

    @Test
    void aSpanWithoutAnyMethodKeepsItsName() {
        assertThat(label("http", CallType.OUTGOING, Map.of("http.url", "https://pay.example/charge")))
                .isEqualTo("http");
    }

    @Test
    void anAppSpanNamedLikeHttpKeepsItsName() {
        assertThat(label("http get", CallType.APP_CODE, Map.of())).isEqualTo("http get");
    }

    @Test
    void aDataStoreCommandNamesItsSystem() {
        assertThat(label("get", CallType.DATA_STORE, Map.of("db.system", "redis")))
                .isEqualTo("get · Redis");
    }

    @Test
    void aDataStoreCommandWithoutSystemKeepsItsName() {
        assertThat(label("get", CallType.DATA_STORE, Map.of())).isEqualTo("get");
    }

    @Test
    void sqlMessagingAndAppSpansKeepTheirNames() {
        assertThat(label("SELECT stock", CallType.SQL, Map.of("db.system", "postgresql")))
                .isEqualTo("SELECT stock");
        assertThat(label("orders.placed send", CallType.MESSAGING, Map.of("messaging.system", "kafka")))
                .isEqualTo("orders.placed send");
        assertThat(label("OrderPublisher#onOrderPlaced", CallType.APP_CODE, Map.of()))
                .isEqualTo("OrderPublisher#onOrderPlaced");
    }
}
