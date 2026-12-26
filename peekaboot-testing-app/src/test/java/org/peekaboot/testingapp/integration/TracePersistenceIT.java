package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.event.SpanDataEvent;
import org.peekaboot.backend.tracing.store.CaptureEventPublisher;
import org.peekaboot.backend.tracing.store.TraceData;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.peekaboot.testingapp.TestingApp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Traces survive a restart. One application writes them and closes; a second one on the same storage
 * directory serves them again, read through the HTTP API wherever it still runs. The applications are
 * this class's own, so their listings hold only its requests, and its log lines carry a tag no other
 * class writes.
 */
// Boots its own applications outside spring-test's context-load lock, like AutoSecuredDashboardIT.
@Isolated
class TracePersistenceIT {

    private static final Logger log = LoggerFactory.getLogger(TracePersistenceIT.class);
    private static final String HTTP_ROWS = "/peekaboot/api/traces?rootActionType=HTTP_REQUEST&limit=1";

    private final String tag = "restart " + UUID.randomUUID();
    private final String cutOffTraceId = TestSpans.newTraceId();
    // a trace with spans but no root never lists, so the one the listing shows has logged a line and nothing more
    private final String listedCutOffTraceId = TestSpans.newTraceId();

    @TempDir
    Path storageDir;

    private static ConfigurableApplicationContext boot(Path dir) {
        return new SpringApplicationBuilder(TestingApp.class)
                .profiles("test")
                .run("--server.port=0", "--peekaboot.storage.enabled=true", "--peekaboot.storage.dir=" + dir);
    }

    /**
     * Spans wait in the exporter's batch until the tracer provider is destroyed: no schedule, and a batch and
     * queue far above what one request makes, so none leaves early and none is dropped. {@code listener}
     * hears every event, and {@code exporter} is a bean: Boot hands every {@code SpanExporter} bean the same
     * batch.
     */
    private static ConfigurableApplicationContext bootHoldingSpans(
            Path dir, ApplicationListener<ApplicationEvent> listener, SpanExporter exporter) {
        return new SpringApplicationBuilder(TestingApp.class)
                .profiles("test")
                .listeners(listener)
                .initializers(context -> context.getBeanFactory().registerSingleton("recordingSpanExporter", exporter))
                .run(
                        "--server.port=0",
                        "--peekaboot.storage.enabled=true",
                        "--peekaboot.storage.dir=" + dir,
                        "--management.opentelemetry.tracing.export.schedule-delay=1h",
                        "--management.opentelemetry.tracing.export.max-batch-size=4096",
                        "--management.opentelemetry.tracing.export.max-queue-size=4096");
    }

    private static void collectSpanIds(JsonNode span, List<String> ids) {
        ids.add(span.path("spanId").asString(""));
        span.path("children").forEach(child -> collectSpanIds(child, ids));
    }

    private static TraceApiClient tracesOf(ConfigurableApplicationContext app) {
        return new TraceApiClient(
                ((WebServerApplicationContext) app).getWebServer().getPort());
    }

    private static String outcome(JsonNode trace) {
        return trace.path("summary").path("outcome").asString("");
    }

    private static String run(JsonNode trace) {
        return trace.path("summary").path("run").asString("");
    }

    private static List<String> callOrigins(JsonNode trace) {
        return trace.findValues("call").stream()
                .flatMap(call -> call.findValuesAsString("origin").stream())
                .toList();
    }

    /** {@code trace} as a restored run serves it: a call target keeps only what its span recorded. */
    private static JsonNode withoutConfigurationParts(JsonNode trace) {
        JsonNode copy = trace.deepCopy();
        copy.findParents("call").forEach(span -> dropConfigurationParts((ObjectNode) span));
        return copy;
    }

    private static void dropConfigurationParts(ObjectNode span) {
        if (!(span.get("call") instanceof ObjectNode call)) {
            return;
        }
        for (String name : List.copyOf(call.propertyNames())) {
            if ("CONFIGURATION".equals(call.path(name).path("origin").asString(""))) {
                call.putNull(name);
            }
        }
        if (call.valueStream().allMatch(JsonNode::isNull)) {
            span.putNull("call");
        }
    }

    /** SQL Studio's match for the trace's first query among the data sources of {@code app}'s run. */
    private static JsonNode studioMatchOfFirstQuery(ConfigurableApplicationContext app, JsonNode trace) {
        String traceId = trace.path("summary").path("traceId").asString();
        String spanId =
                trace.path("data").path("queries").path(0).path("spanId").asString();
        int port = ((WebServerApplicationContext) app).getWebServer().getPort();
        return SqlStudioApi.ok(SqlStudioApi.on(port).get("/data-sources/match?trace=" + traceId + "&span=" + spanId));
    }

    private List<String> taggedMessages(PeekabootApi api) {
        List<String> messages = new ArrayList<>();
        api.getJson("/peekaboot/api/logs?q={q}", tag)
                .path("logs")
                .forEach(line -> messages.add(line.path("message").asString("") + "|"
                        + line.path("traceId").isNull()));
        return messages;
    }

    /** Follows {@code next} from the first page, one row a page, for at most ten pages. */
    private static List<String> pagedTraceIds(PeekabootApi api) {
        List<String> ids = new ArrayList<>();
        JsonNode page = api.getJson(HTTP_ROWS);
        for (int i = 0; i < 10; i++) {
            page.path("traces")
                    .forEach(row -> ids.add(row.path("summary").path("traceId").asString("")));
            if (page.path("next").isNull()) {
                return ids;
            }
            page = api.getJson(HTTP_ROWS + "&cursor={cursor}", page.path("next").asString());
        }
        throw new AssertionError("the listing never ran out of pages: " + ids);
    }

    private static JsonNode problemOf(PeekabootApi api, String path, String cursor) {
        return api.restClient()
                .get()
                .uri(path + "&cursor={cursor}", cursor)
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) ->
                        PeekabootApi.readJson(new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
    }

    /** The digest records a trace once its root is stored, and restores off the startup path, so the count is awaited. */
    private static JsonNode awaitBoomEntry(PeekabootApi api, int count) {
        return await().atMost(Duration.ofSeconds(15))
                .until(
                        () -> api.getJson("/peekaboot/api/errors?route=/boom")
                                .path("errors")
                                .path(0),
                        entry -> entry.path("count").asInt() == count);
    }

    /** What a run that held its spans until the close left behind, read the moment close() returned. */
    private record HeldRun(
            String traceId,
            List<String> exportedBeforeClose,
            List<String> exportedWhenCloseReturned,
            TraceData heldAtClose) {}

    private HeldRun runHoldingSpansUntilTheClose() {
        AtomicBoolean closing = new AtomicBoolean();
        List<String> exportedBeforeClose = new CopyOnWriteArrayList<>();
        List<String> exportedAtClose = new CopyOnWriteArrayList<>();
        // A method reference would evaluate the conditional receiver once; PMD false positive:
        // https://github.com/pmd/pmd/pull/7596
        @SuppressWarnings("PMD.LambdaCanBeMethodReference")
        Consumer<String> exportedTo = traceId -> (closing.get() ? exportedAtClose : exportedBeforeClose).add(traceId);
        try (ConfigurableApplicationContext first = bootHoldingSpans(
                storageDir,
                event -> {
                    if (event instanceof ContextClosedEvent) {
                        closing.set(true);
                    }
                },
                new RecordingSpanExporter(exportedTo))) {
            TraceStore firstStore = first.getBean(TraceStore.class);
            String id = tracesOf(first).get("/persons");
            first.close();
            // an export that outlasted the tracer provider's wait lands after this line, so it is not in the copy
            List<String> exportedWhenCloseReturned = List.copyOf(exportedAtClose);
            return new HeldRun(
                    id,
                    exportedBeforeClose,
                    exportedWhenCloseReturned,
                    firstStore.getTrace(id).orElseThrow().snapshot());
        }
    }

    /** The batch leaves with the tracer provider's destruction: nothing before the close, all of it by the time the close returns. */
    @Test
    void spansHeldInTheBatchAreExportedDuringTheClose() {
        HeldRun run = runHoldingSpansUntilTheClose();

        assertThat(run.exportedBeforeClose())
                .as("traces exported before the close")
                .doesNotContain(run.traceId());
        assertThat(run.exportedWhenCloseReturned())
                .as("traces exported when the close returned")
                .contains(run.traceId());
        assertThat(run.heldAtClose().complete()).as("the first run's trace").isTrue();
    }

    /**
     * A request that ended just before a graceful close restores as it ended. Its spans still wait in the
     * exporter's batch at the close, which only the tracer provider's destruction exports, so the journal
     * must close after that. The first run's API is gone by then, so its store is read directly.
     */
    @Test
    void aRequestThatEndedJustBeforeTheCloseRestoresComplete() {
        HeldRun run = runHoldingSpansUntilTheClose();

        try (ConfigurableApplicationContext second = boot(storageDir)) {
            JsonNode restored =
                    tracesOf(second).awaitTrace(run.traceId(), trace -> !"IN_PROGRESS".equals(outcome(trace)));

            assertThat(outcome(restored)).isEqualTo("OK");
            assertThat(restored.path("summary").path("complete").asBoolean(false))
                    .isTrue();
            List<String> restoredSpanIds = new ArrayList<>();
            collectSpanIds(restored.path("data").path("rootSpan"), restoredSpanIds);
            restored.path("data").path("orphans").forEach(orphan -> collectSpanIds(orphan, restoredSpanIds));
            assertThat(restoredSpanIds)
                    .containsExactlyInAnyOrderElementsOf(run.heldAtClose().spans().stream()
                            .map(SpanData::spanId)
                            .toList());
        }
    }

    @Test
    void tracesLogsAndRunsSurviveARestart() {
        String okId;
        String failedId;
        JsonNode okBefore;
        JsonNode failedBefore;
        String rowCursorBefore;
        String logCursorBefore;
        JsonNode matchedBefore;

        try (ConfigurableApplicationContext first = boot(storageDir)) {
            TraceApiClient traces = tracesOf(first);
            okId = traces.getAndAwaitComplete("/persons");
            failedId = traces.getAndAwaitComplete("/boom");
            // the test thread runs outside any trace, so these are lines the untraced ring keeps
            log.info("{} one", tag);
            log.info("{} two", tag);
            leaveTheCutOffTracesInProgress(first, traces);
            rowCursorBefore = traces.api().getJson(HTTP_ROWS).path("next").asString("");
            logCursorBefore = traces.api()
                    .getJson("/peekaboot/api/logs?q={q}&limit=1", tag)
                    .path("next")
                    .asString("");
            assertThat(rowCursorBefore).as("the trace listing's page token").isNotBlank();
            assertThat(logCursorBefore).as("the log search's page token").isNotBlank();
            okBefore = traces.awaitTrace(okId, TraceApiClient.COMPLETE);
            failedBefore = traces.awaitTrace(failedId, TraceApiClient.COMPLETE);
            matchedBefore = studioMatchOfFirstQuery(first, okBefore);
        }

        try (ConfigurableApplicationContext second = boot(storageDir)) {
            TraceApiClient traces = tracesOf(second);
            PeekabootApi api = traces.api();

            // the journal's thread restores, then ends the earlier run, so INTERRUPTED means the restore is done
            JsonNode cutOff = traces.awaitTrace(cutOffTraceId, trace -> "INTERRUPTED".equals(outcome(trace)));
            JsonNode okAfter = traces.awaitTrace(okId, TraceApiClient.COMPLETE);
            JsonNode failedAfter = traces.awaitTrace(failedId, TraceApiClient.COMPLETE);

            assertThat(callOrigins(okBefore))
                    .as("the first run fills in what its spans left out from its configuration")
                    .contains("CONFIGURATION");
            assertThat(callOrigins(okAfter))
                    .as("a later run shows only what the spans recorded")
                    .isNotEmpty()
                    .doesNotContain("CONFIGURATION");
            assertThat(okAfter)
                    .as("the /persons trace, as the first run served it, less what its configuration supplied")
                    .isEqualTo(withoutConfigurationParts(okBefore));
            assertThat(failedAfter)
                    .as("the /boom trace, as the first run served it")
                    .isEqualTo(failedBefore);
            assertStudioMatchesTheEarlierRun(matchedBefore, studioMatchOfFirstQuery(second, okAfter));
            assertThat(cutOff.path("summary").path("complete").asBoolean(true)).isFalse();
            ApiContract.servedBy(api).assertOk("/peekaboot/api/traces/{traceId}", cutOff);
            assertThat(run(cutOff)).isEqualTo(run(okBefore)).isNotBlank();
            assertThat(traces.listedTraceIds("outcome=interrupted")).contains(listedCutOffTraceId);
            assertThat(traces.listedTraceIds("outcome=in_progress")).doesNotContain(listedCutOffTraceId);
            assertThat(taggedMessages(api)).containsExactly(tag + " two|true", tag + " one|true");

            List<JsonNode> runs = lifecycleRunsOfBothBoots(api);
            assertThat(runs)
                    .filteredOn(row -> row.path("startedAt").asString("").equals(run(okBefore)))
                    .as("the first run among the lifecycle runs")
                    .singleElement()
                    .satisfies(row ->
                            assertThat(row.path("running").asBoolean(true)).isFalse());

            JsonNode rowRefusal = problemOf(api, HTTP_ROWS, rowCursorBefore);
            JsonNode logRefusal = problemOf(api, "/peekaboot/api/logs?limit=1", logCursorBefore);
            assertRefusedAsFromBeforeTheRestart(rowRefusal);
            assertRefusedAsFromBeforeTheRestart(logRefusal);

            String newId = traces.getAndAwaitComplete("/persons");
            log.info("{} three", tag);
            assertThat(pagedTraceIds(api)).containsExactly(newId, failedId, okId);
            assertThat(taggedMessages(api)).containsExactly(tag + " three|true", tag + " two|true", tag + " one|true");
            String newRun = run(traces.awaitTrace(newId, TraceApiClient.COMPLETE));
            assertThat(runs)
                    .filteredOn(row -> row.path("running").asBoolean(false))
                    .as("the running run among the lifecycle runs")
                    .singleElement()
                    .satisfies(row -> assertThat(newRun)
                            .as("the new trace's run")
                            .isEqualTo(row.path("startedAt").asString("")));
        }
    }

    private void leaveTheCutOffTracesInProgress(ConfigurableApplicationContext app, TraceApiClient traces) {
        CaptureEventPublisher capture = app.getBean(CaptureEventPublisher.class);
        capture.publishEvent(new SpanDataEvent(TraceShapes.orphanQuery(cutOffTraceId)));
        capture.publishEvent(new LogCapturedEvent(
                listedCutOffTraceId,
                null,
                Instant.now(),
                "INFO",
                TracePersistenceIT.class.getName(),
                Thread.currentThread().getName(),
                "looking up the person",
                null));
        traces.awaitTrace(cutOffTraceId, trace -> "IN_PROGRESS".equals(outcome(trace)));
        traces.awaitTrace(listedCutOffTraceId, trace -> "IN_PROGRESS".equals(outcome(trace)));
        assertThat(traces.listedTraceIds("outcome=in_progress")).contains(listedCutOffTraceId);
    }

    private static void assertStudioMatchesTheEarlierRun(JsonNode matchedBefore, JsonNode matchedAfter) {
        assertThat(matchedBefore.path("earlierRun").asBoolean(true)).isFalse();
        assertThat(matchedBefore.path("dataSource").asString("")).isNotBlank();
        assertThat(matchedAfter)
                .as("SQL Studio still matches the query among the data sources of this run")
                .isEqualTo(PeekabootApi.readJson("{\"dataSource\": \""
                        + matchedBefore.path("dataSource").asString() + "\", \"earlierRun\": true}"));
    }

    private static List<JsonNode> lifecycleRunsOfBothBoots(PeekabootApi api) {
        return await().until(
                        () -> {
                            List<JsonNode> listed = new ArrayList<>();
                            api.getJson("/peekaboot/api/lifecycle/runs")
                                    .path("runs")
                                    .forEach(listed::add);
                            return listed;
                        },
                        listed -> listed.size() >= 2);
    }

    private static void assertRefusedAsFromBeforeTheRestart(JsonNode refusal) {
        assertThat(refusal.path("status").asInt()).isEqualTo(400);
        assertThat(refusal.path("parameter").asString("")).isEqualTo("cursor");
        assertThat(refusal.path("detail").asString("")).contains("before the application restarted");
    }

    /**
     * The error digest is kept beside the traces: the next run serves the count the first one reached,
     * and its own failure adds to it under a second run. These applications are this class's own, so
     * the /boom entry counts only this test's requests.
     */
    @Test
    void theErrorDigestSurvivesARestart() {
        String firstRun;
        try (ConfigurableApplicationContext first = boot(storageDir)) {
            TraceApiClient traces = tracesOf(first);
            traces.get("/boom");
            traces.get("/boom");
            firstRun = awaitBoomEntry(traces.api(), 2).path("runs").path(0).asString();
        }

        try (ConfigurableApplicationContext second = boot(storageDir)) {
            TraceApiClient traces = tracesOf(second);
            JsonNode restored = awaitBoomEntry(traces.api(), 2);
            assertThat(restored.path("runs").valueStream().map(JsonNode::asString))
                    .containsExactly(firstRun);

            String failed = traces.get("/boom");
            JsonNode counted = awaitBoomEntry(traces.api(), 3);
            assertThat(counted.path("lastTraceId").asString()).isEqualTo(failed);
            assertThat(counted.path("runs")).hasSize(2);
        }
    }

    /** Tells {@code exported} the trace of every span the tracer provider exports. */
    private record RecordingSpanExporter(Consumer<String> exported) implements SpanExporter {

        @Override
        public CompletableResultCode export(Collection<io.opentelemetry.sdk.trace.data.SpanData> spans) {
            spans.forEach(span -> exported.accept(span.getTraceId()));
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    }
}
