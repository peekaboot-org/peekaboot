package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.micrometer.tracing.Span;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;

/**
 * Proves request-parameter and SQL masking end to end through the real HTTP API and a
 * real Spring context - a unit test on the mapper/filter alone does not cover it:
 * RequestCaptureFilter's header masking and QueryExtractor's own unit tests can be green
 * while parameters and the query string leak, because neither exercises those parts.
 * The assertions run against {@code /api/traces/{traceId}}, the only trace
 * endpoint, so it is the only path this masking has to hold on.
 *
 * <p>The secret-bearing endpoints it drives come from {@code MaskingFixtureController}, a bean
 * of {@code SharedFixturesConfig}, so this class shares the suite's context instead of forking
 * one for a fixture.
 */
class RequestAndQueryMaskingIT extends TestingAppITBase {

    @Autowired
    private TraceStore traceStore;

    @Test
    void aSecretBearingQueryParameterComesBackMaskedFromTheTraceApi() {
        String traceId = traces.get("/masking-test/search?api_key=AKIAABCDEFGHIJKLMNOP&q=widgets");

        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode queryParams = trace.path("data")
                .path("httpExchange")
                .path("request")
                .path("params")
                .path("query");
        assertThat(queryParams.path("api_key").get(0).asString()).isEqualTo("******");
        assertThat(queryParams.path("q").get(0).asString()).isEqualTo("widgets");
        assertThat(trace.path("data")
                        .path("httpExchange")
                        .path("request")
                        .path("query")
                        .asString())
                .isEqualTo("api_key=******&q=widgets");
    }

    @Test
    void aSecretBearingFormFieldComesBackMaskedFromTheTraceApi() {
        ResponseEntity<Void> response = api.restClient()
                .post()
                .uri("/masking-test/login")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body("username=alice&password=hunter2")
                .retrieve()
                .toBodilessEntity();

        JsonNode trace =
                traces.awaitTrace(TraceApiClient.traceIdOf(response.getHeaders()), TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode formParams = trace.path("data")
                .path("httpExchange")
                .path("request")
                .path("params")
                .path("form");
        assertThat(formParams.path("password").get(0).asString()).isEqualTo("******");
        assertThat(formParams.path("username").get(0).asString()).isEqualTo("alice");
    }

    /** The id is no number, so the request answers 400 and its trace is captured all the same. */
    @Test
    void aCredentialInThePathComesBackMaskedFromTheTraceApi() {
        String token = "ey" + "J".repeat(20) + ".ey" + "J".repeat(20) + "." + "a".repeat(12);
        String traceId = traces.get("/persons/" + token);

        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(trace.path("summary").path("request").path("path").asString())
                .isEqualTo("/persons/******");
        assertThat(trace.path("data")
                        .path("httpExchange")
                        .path("request")
                        .path("path")
                        .asString())
                .isEqualTo("/persons/******");
        assertThat(trace.toString()).doesNotContain(token);
    }

    /** Tomcat strips the parameter before routing, so {@code /persons} answers 200 while the raw URI keeps the id. */
    @Test
    void aSessionIdInThePathComesBackMaskedFromTheTraceApi() {
        String traceId = traces.get("/persons;jsessionid=PKSESSIONID42");

        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(trace.path("summary").path("request").path("path").asString())
                .contains(";jsessionid=******");
        assertThat(trace.path("data")
                        .path("httpExchange")
                        .path("request")
                        .path("path")
                        .asString())
                .contains(";jsessionid=******");
        assertThat(SpanTree.tagValues(trace, "http.url"))
                .isNotEmpty()
                .allSatisfy(url -> assertThat(url).contains(";jsessionid=******"));
        assertThat(trace.toString()).doesNotContain("PKSESSIONID42");
    }

    @Test
    void aSessionIdInThePathComesBackMaskedFromTheTraceListing() {
        String traceId = traces.getAndAwaitComplete("/persons;jsessionid=PKSESSIONID43");

        JsonNode row = traces.listedTraces("bucket=all").stream()
                .filter(trace -> traceId.equals(TraceApiClient.traceId(trace)))
                .findFirst()
                .orElseThrow();

        assertThat(row.toString()).contains(";jsessionid=******").doesNotContain("PKSESSIONID43");
    }

    @Test
    void aSessionIdInALoggedUriComesBackMaskedFromTheLogsApiAndTheTrace() {
        String traceId = traces.getAndAwaitComplete("/masking-test/session-echo;jsessionid=PKSESSIONID44");

        JsonNode logs = api.getJson("/peekaboot/api/logs?traceId={traceId}", traceId);
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.COMPLETE);

        assertThat(logs.path("logs")).isNotEmpty();
        assertThat(logs.toString())
                .contains("served /masking-test/session-echo;jsessionid=******")
                .doesNotContain("PKSESSIONID44");
        assertThat(trace.toString())
                .contains("served /masking-test/session-echo;jsessionid=******")
                .doesNotContain("PKSESSIONID44");
    }

    @Test
    void aSessionIdInAFailureMessageComesBackMaskedFromTheErrorDigest() {
        String traceId = traces.getAndAwaitComplete("/masking-test/session-failure;jsessionid=PKSESSIONID45");

        JsonNode errors = await().atMost(Duration.ofSeconds(15))
                .until(
                        () -> api.getJson("/peekaboot/api/errors?route={route}", "/masking-test/session-failure"),
                        digest -> !digest.path("errors").isEmpty());
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.COMPLETE);

        assertThat(errors.toString())
                .contains("failed /masking-test/session-failure;jsessionid=******")
                .doesNotContain("PKSESSIONID45");
        assertThat(trace.toString()).doesNotContain("PKSESSIONID45");
    }

    /**
     * The captured span is written straight to the real TraceStore bean rather than
     * triggered through an actual JDBC call, so this test can isolate what it's actually
     * proving - that the trace endpoint's real HTTP-facing response masks the SQL
     * it serves, not just the QueryExtractor unit in isolation - from the separate question
     * of which tag a real driver populates. Using a directly-added SpanData with a
     * "db.statement" tag (the shape QueryExtractorTest already covers in isolation, and the
     * one DashboardTraceViewIT already uses) keeps this test about the HTTP-surface
     * masking behaviour regardless of which of QueryExtractor.findSql's recognised tags
     * ("db.query.text", "db.statement" or "jdbc.query[...]") produced the SQL.
     */
    @Test
    void sqlCarryingACredentialShapedValueComesBackMaskedFromTheTraceApi() {
        String traceId = TestSpans.newTraceId();
        traceStore.addSpan(TestSpans.span(traceId, "root")
                .named("GET /masking-test/sql-fixture")
                .kind(Span.Kind.SERVER)
                .at(0, 50)
                .build());
        traceStore.addSpan(TestSpans.span(traceId, "db")
                .parent("root")
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(5, 15)
                .tag("db.system", "h2")
                .tag(
                        "db.statement",
                        "INSERT INTO webhooks (callback_url) VALUES "
                                + "('https://admin:hunter2@internal.example.com/callback')")
                .build());

        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(trace.path("data").path("queries")).hasSize(1);
        String sql = trace.path("data")
                .path("queries")
                .get(0)
                .path("statement")
                .path("text")
                .asString();
        assertThat(sql)
                .isEqualTo("INSERT INTO webhooks (callback_url) VALUES "
                        + "('https://******@internal.example.com/callback')");
    }

    /** A bind value is masked by the same value rules as the SQL around it. */
    @Test
    void aCredentialShapedBindParameterComesBackMaskedFromTheTraceApi() {
        String traceId = TestSpans.newTraceId();
        traceStore.addSpan(TestSpans.span(traceId, "root")
                .named("GET /masking-test/params-fixture")
                .kind(Span.Kind.SERVER)
                .at(0, 50)
                .build());
        traceStore.addSpan(TestSpans.span(traceId, "db")
                .parent("root")
                .named("query")
                .kind(Span.Kind.CLIENT)
                .at(5, 15)
                .tag("db.system", "h2")
                .tag("db.statement", "INSERT INTO tokens (value) VALUES (?)")
                .tag(QueryParameterTags.PARAMETERS_TAG, "[[\"'ghp_" + "a".repeat(36) + "'\"]]")
                .build());

        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(trace.path("data")
                        .path("queries")
                        .get(0)
                        .path("statement")
                        .path("parameters")
                        .toString())
                .isEqualTo("[[\"'******'\"]]");
    }
}
