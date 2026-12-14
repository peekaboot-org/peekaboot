package org.peekaboot.backend.tracing.bridge.otel;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.trace.TestSpanData;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.stacktrace.CapturedStackTraces;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.event.CapturedExceptionInfo;
import org.peekaboot.backend.tracing.event.CapturedText;
import org.peekaboot.backend.tracing.event.SpanDataEvent;
import org.peekaboot.backend.tracing.event.TraceDiscardedEvent;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;
import org.peekaboot.backend.tracing.tags.StaticResourceMarker;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.context.ApplicationEventPublisher;

class OtelSpanExporterTest {

    private static final AttributeKey<String> SERVICE_NAME_KEY = AttributeKey.stringKey("service.name");
    private static final AttributeKey<String> HTTP_URL_KEY = AttributeKey.stringKey("http.url");
    private static final AttributeKey<String> HTTP_TARGET_KEY = AttributeKey.stringKey("http.target");
    private static final AttributeKey<String> URL_PATH_KEY = AttributeKey.stringKey("url.path");
    private static final AttributeKey<String> STATUS_KEY = AttributeKey.stringKey("status");
    private static final AttributeKey<String> STATIC_RESOURCE_KEY =
            AttributeKey.stringKey(StaticResourceMarker.TAG_KEY);
    private static final long START_NANOS =
            Instant.parse("2026-01-01T00:00:00Z").getEpochSecond() * 1_000_000_000L;

    private InMemoryTraceStore storage;
    private List<SpanDataEvent> publishedEvents;
    private List<TraceDiscardedEvent> publishedDiscards;
    private ApplicationEventPublisher eventPublisher;
    private OtelSpanExporter exporter;

    /** The span whose listener throws; null while every listener works. */
    private String failingSpanId;

    @BeforeEach
    void setUp() {
        storage = TraceStores.withDefaults();
        publishedEvents = new ArrayList<>();
        publishedDiscards = new ArrayList<>();
        eventPublisher = event -> {
            if (event instanceof SpanDataEvent spanDataEvent) {
                if (spanDataEvent.spanData().spanId().equals(failingSpanId)) {
                    throw new IllegalStateException("listener failed");
                }
                publishedEvents.add(spanDataEvent);
                storage.addSpan(spanDataEvent.spanData());
            } else if (event instanceof TraceDiscardedEvent discarded) {
                publishedDiscards.add(discarded);
                storage.discard(discarded.traceId());
            }
        };
        exporter = new OtelSpanExporter(eventPublisher, PeekabootPaths.defaults());
    }

    @Test
    void assignsIncreasingCreationOrdersInExportOrder() {
        String traceId = "0123456789abcdef0123456789abcdef";
        exporter.export(List.of(
                createTestSpan(traceId, "0000000000000001", "first", SpanKind.SERVER),
                createTestSpan(traceId, "0000000000000002", "second", SpanKind.CLIENT)));

        List<org.peekaboot.backend.tracing.event.SpanData> spans = storedSpans(traceId);
        assertThat(spans).hasSize(2);
        assertThat(spans.get(1).creationOrder()).isGreaterThan(spans.get(0).creationOrder());
    }

    @Test
    void convertsAndPublishesAnOtelSpan() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String spanId = "0123456789abcdef";
        SpanData otelSpan = createTestSpan(traceId, spanId, "test-operation", SpanKind.SERVER);

        CompletableResultCode result = exporter.export(List.of(otelSpan));

        assertThat(result.isSuccess()).isTrue();
        assertThat(publishedEvents).hasSize(1);

        List<org.peekaboot.backend.tracing.event.SpanData> spans = storedSpans(traceId);
        assertThat(spans).hasSize(1);

        org.peekaboot.backend.tracing.event.SpanData stored = spans.getFirst();
        assertThat(stored.name()).isEqualTo("test-operation");
        assertThat(stored.kind()).isEqualTo(io.micrometer.tracing.Span.Kind.SERVER);
        assertThat(stored.traceId()).isEqualTo(traceId);
        assertThat(stored.spanId()).isEqualTo(spanId);
    }

    @Test
    void exportsEachSpanIntoItsOwnTrace() {
        String traceId1 = "aaaabbbbccccddddeeeeffffaaaabbbb";
        String traceId2 = "aaaabbbbccccddddeeeeffffaaaabbbc";

        SpanData span1 = createTestSpan(traceId1, "aaaa000000000001", "op1", SpanKind.CLIENT);
        SpanData span2 = createTestSpan(traceId1, "aaaa000000000002", "op2", SpanKind.SERVER);
        SpanData span3 = createTestSpan(traceId2, "aaaa000000000003", "op3", SpanKind.PRODUCER);

        exporter.export(List.of(span1, span2, span3));

        assertThat(publishedEvents).hasSize(3);
        assertThat(storedSpans(traceId1))
                .extracting(org.peekaboot.backend.tracing.event.SpanData::spanId)
                .containsExactly("aaaa000000000001", "aaaa000000000002");
        assertThat(storedSpans(traceId2))
                .extracting(org.peekaboot.backend.tracing.event.SpanData::spanId)
                .containsExactly("aaaa000000000003");
    }

    @Test
    void aSpanWhoseListenerThrowsDoesNotCostTheRestOfItsBatch() {
        String traceId = "0123456789abcdef0123456789abcdef";
        failingSpanId = "0000000000000002";
        try (LogCapture capture = LogCapture.attach(OtelSpanExporter.class)) {
            CompletableResultCode result = exporter.export(List.of(
                    createTestSpan(traceId, "0000000000000001", "first", SpanKind.SERVER),
                    createTestSpan(traceId, failingSpanId, "second", SpanKind.CLIENT),
                    createTestSpan(traceId, "0000000000000003", "third", SpanKind.CLIENT)));

            assertThat(result.isSuccess()).isTrue();
            assertThat(storedSpans(traceId))
                    .extracting(org.peekaboot.backend.tracing.event.SpanData::spanId)
                    .containsExactly("0000000000000001", "0000000000000003");
            assertThat(capture.appender().list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Peekaboot traces: could not store span 0000000000000002 of trace " + traceId
                                + " (java.lang.IllegalStateException: listener failed); later failures are not logged");
            });
        }
    }

    @Test
    void warnsOnceHoweverManySpansFail() {
        String firstTraceId = "0123456789abcdef0123456789abcdef";
        String secondTraceId = "fedcba9876543210fedcba9876543210";
        failingSpanId = "0000000000000002";
        try (LogCapture capture = LogCapture.attach(OtelSpanExporter.class)) {
            exporter.export(List.of(
                    createTestSpan(firstTraceId, failingSpanId, "failing", SpanKind.SERVER),
                    createTestSpan(firstTraceId, "0000000000000003", "stored", SpanKind.CLIENT)));
            exporter.export(List.of(
                    createTestSpan(secondTraceId, failingSpanId, "failing", SpanKind.SERVER),
                    createTestSpan(secondTraceId, "0000000000000003", "stored", SpanKind.CLIENT)));

            assertThat(storedSpans(secondTraceId))
                    .extracting(org.peekaboot.backend.tracing.event.SpanData::spanId)
                    .containsExactly("0000000000000003");
            assertThat(capture.appender().list)
                    .singleElement()
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .isEqualTo("Peekaboot traces: could not store span 0000000000000002 of trace " + firstTraceId
                            + " (java.lang.IllegalStateException: listener failed); later failures are not logged");
        }
    }

    /**
     * The exporter buffers nothing, so a flush has nothing to wait for: it must complete
     * synchronously (the SDK's BatchSpanProcessor blocks on it) and leave later exports intact.
     */
    @Test
    void flushCompletesImmediatelyWithoutDroppingLaterExports() {
        String traceId = "0123456789abcdef0123456789abcdef";

        CompletableResultCode result = exporter.flush();
        exporter.export(List.of(createTestSpan(traceId, "0000000000000001", "after-flush", SpanKind.SERVER)));

        assertThat(result.isDone()).isTrue();
        assertThat(result.isSuccess()).isTrue();
        assertThat(publishedEvents).hasSize(1);
    }

    @Test
    void shutdownCompletesImmediately() {
        CompletableResultCode result = exporter.shutdown();

        assertThat(result.isDone()).isTrue();
        assertThat(result.isSuccess()).isTrue();
    }

    @Test
    void skipsSpanWhenPathAttributeMatchesAnExcludedPrefix() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "GET /actuator/health", SpanKind.SERVER)
                .setAttributes(Attributes.of(URL_PATH_KEY, "/actuator/health"))
                .build();

        exporter.export(List.of(span));

        assertThat(publishedEvents).isEmpty();
        assertThat(storage.getTrace(traceId)).isEmpty();
    }

    /**
     * Children export before their root, so the JDBC span of a {@code /actuator/health}
     * probe is already stored when the root arrives without a path Peekaboot keeps;
     * skipping that root discards what its trace has stored.
     */
    @Test
    void skippingARootSpanDiscardsWhatItsTraceHasAlreadyStored() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String rootSpanId = "0000000000000001";
        SpanContext rootContext =
                SpanContext.create(traceId, rootSpanId, TraceFlags.getSampled(), TraceState.getDefault());
        SpanData jdbcChild = testSpanBuilder(traceId, "0000000000000002", "connection", SpanKind.CLIENT)
                .setParentSpanContext(rootContext)
                .setAttributes(Attributes.of(AttributeKey.stringKey("jdbc.datasource.name"), "dataSource"))
                .build();
        SpanData root = testSpanBuilder(traceId, rootSpanId, "GET /actuator/health", SpanKind.SERVER)
                .setAttributes(Attributes.of(URL_PATH_KEY, "/actuator/health"))
                .build();

        exporter.export(List.of(jdbcChild));
        assertThat(storage.getTrace(traceId)).isPresent();
        exporter.export(List.of(root));

        assertThat(publishedDiscards).containsExactly(new TraceDiscardedEvent(traceId, null));
        assertThat(storage.getTrace(traceId)).isEmpty();
    }

    /**
     * A probe that sends a {@code traceparent} header: its server span is no root, and the same
     * span ends a request that called its own excluded path. The discard names the span, and
     * the store's listener tells the two apart.
     */
    @Test
    void skippingAServerSpanThatContinuesARemoteCallerNamesItForTheDiscard() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String spanId = "0000000000000001";
        SpanContext caller = SpanContext.createFromRemoteParent(
                traceId, "aaaaaaaaaaaaaaaa", TraceFlags.getSampled(), TraceState.getDefault());

        exporter.export(List.of(
                healthCheck(traceId, spanId).setParentSpanContext(caller).build()));

        assertThat(publishedEvents).isEmpty();
        assertThat(publishedDiscards).containsExactly(new TraceDiscardedEvent(traceId, spanId));
    }

    /** A parent in this process is exported and stored, so the trace is its request's to keep. */
    @Test
    void skippingAServerSpanUnderALocalParentDiscardsNothing() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanContext localParent =
                SpanContext.create(traceId, "aaaaaaaaaaaaaaaa", TraceFlags.getSampled(), TraceState.getDefault());

        exporter.export(List.of(healthCheck(traceId, "0000000000000001")
                .setParentSpanContext(localParent)
                .build()));

        assertThat(publishedEvents).isEmpty();
        assertThat(publishedDiscards).isEmpty();
    }

    /** Its handler span ends first and is stored, so the request's own span takes the trace along. */
    @Test
    void aMarkedServerSpanBelow400IsDroppedWithItsTrace() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String rootSpanId = "0000000000000001";
        SpanData handler = testSpanBuilder(traceId, "0000000000000002", "ResourceHttpRequestHandler", SpanKind.INTERNAL)
                .setParentSpanContext(
                        SpanContext.create(traceId, rootSpanId, TraceFlags.getSampled(), TraceState.getDefault()))
                .build();

        exporter.export(List.of(handler));
        exporter.export(List.of(staticAsset(traceId, rootSpanId, "200")));

        assertThat(publishedEvents)
                .extracting(event -> event.spanData().spanId())
                .containsExactly("0000000000000002");
        assertThat(publishedDiscards).containsExactly(new TraceDiscardedEvent(traceId, null));
        assertThat(storage.getTrace(traceId)).isEmpty();
    }

    @Test
    void aNotModifiedStaticAssetIsDropped() {
        String traceId = "0123456789abcdef0123456789abcdef";

        exporter.export(List.of(staticAsset(traceId, "0000000000000001", "304")));

        assertThat(publishedEvents).isEmpty();
        assertThat(publishedDiscards).containsExactly(new TraceDiscardedEvent(traceId, null));
    }

    @Test
    void aMarkedServerSpanAt404IsKeptWithoutTheMarker() {
        String traceId = "0123456789abcdef0123456789abcdef";

        exporter.export(List.of(staticAsset(traceId, "0000000000000001", "404")));

        assertThat(publishedDiscards).isEmpty();
        assertThat(storedSpan(traceId).tags())
                .containsEntry("status", "404")
                .doesNotContainKey(StaticResourceMarker.TAG_KEY);
    }

    /** A failure after a committed 200 leaves the status below 400; the container logs it after the span ends. */
    @Test
    void aMarkedServerSpanThatFailedBelow400IsKept() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData failed = testSpanBuilder(traceId, "0000000000000001", "GET /**", SpanKind.SERVER)
                .setStatus(StatusData.error())
                .setAttributes(Attributes.of(
                        URL_PATH_KEY, "/fixtures/static-asset.css", STATUS_KEY, "200", STATIC_RESOURCE_KEY, "true"))
                .build();

        exporter.export(List.of(failed));

        assertThat(publishedDiscards).isEmpty();
        assertThat(storedSpan(traceId).tags()).doesNotContainKey(StaticResourceMarker.TAG_KEY);
    }

    @Test
    void aMarkedServerSpanWithoutAStatusIsKept() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "GET /**", SpanKind.SERVER)
                .setAttributes(Attributes.of(URL_PATH_KEY, "/fixtures/static-asset.css", STATIC_RESOURCE_KEY, "true"))
                .build();

        exporter.export(List.of(span));

        assertThat(publishedDiscards).isEmpty();
        assertThat(storedSpan(traceId).tags()).doesNotContainKey(StaticResourceMarker.TAG_KEY);
    }

    @Test
    void anUnmarkedServerSpanAt200IsKept() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "GET /persons", SpanKind.SERVER)
                .setAttributes(Attributes.of(URL_PATH_KEY, "/persons", STATUS_KEY, "200"))
                .build();

        exporter.export(List.of(span));

        assertThat(publishedDiscards).isEmpty();
        assertThat(storedSpans(traceId)).hasSize(1);
    }

    /**
     * A health check against another service carries a remote URL whose path starts with an
     * excluded prefix. Dropping it would leave a silent gap where the slowest call may be.
     */
    @Test
    void keepsAClientSpanWhoseRemotePathStartsWithAnExcludedPrefix() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String rootSpanId = "0000000000000001";
        SpanContext rootContext =
                SpanContext.create(traceId, rootSpanId, TraceFlags.getSampled(), TraceState.getDefault());
        SpanData healthCheck = testSpanBuilder(traceId, "0000000000000002", "GET", SpanKind.CLIENT)
                .setParentSpanContext(rootContext)
                .setAttributes(Attributes.of(HTTP_URL_KEY, "http://other/actuator/health"))
                .build();
        SpanData root = testSpanBuilder(traceId, rootSpanId, "GET /api/users", SpanKind.SERVER)
                .setAttributes(Attributes.of(URL_PATH_KEY, "/api/users"))
                .build();

        exporter.export(List.of(healthCheck, root));

        assertThat(storedSpans(traceId))
                .extracting(org.peekaboot.backend.tracing.event.SpanData::spanId)
                .containsExactly("0000000000000002", rootSpanId);
    }

    /**
     * A host route that spells Peekaboot's prefix deeper in its own path is not Peekaboot's
     * request. The prefixes match where the path starts, so the whole trace stays.
     */
    @Test
    void keepsAHostRouteWhosePathSpellsThePeekabootPrefix() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String rootSpanId = "0000000000000001";
        SpanContext rootContext =
                SpanContext.create(traceId, rootSpanId, TraceFlags.getSampled(), TraceState.getDefault());
        SpanData jdbcChild = testSpanBuilder(traceId, "0000000000000002", "select", SpanKind.CLIENT)
                .setParentSpanContext(rootContext)
                .build();
        SpanData root = testSpanBuilder(traceId, rootSpanId, "GET /admin/peekaboot/status", SpanKind.SERVER)
                .setAttributes(Attributes.of(URL_PATH_KEY, "/admin/peekaboot/status"))
                .build();

        exporter.export(List.of(jdbcChild, root));

        assertThat(storedSpans(traceId))
                .extracting(org.peekaboot.backend.tracing.event.SpanData::spanId)
                .containsExactly("0000000000000002", rootSpanId);
    }

    @Test
    void exportsSpanWhenPathDoesNotMatchAnyExclusionRule() {
        // Negative control for the skip tests above: a span whose path clearly
        // isn't excluded must actually be exported, not just "not asserted".
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "GET /api/users", SpanKind.SERVER)
                .setAttributes(Attributes.of(URL_PATH_KEY, "/api/users"))
                .build();

        exporter.export(List.of(span));

        assertThat(publishedEvents).hasSize(1);
        assertThat(storage.getTrace(traceId)).isPresent();
    }

    @Test
    void prefersUrlPathOverHttpTargetTagWhenBothPresent() {
        // url.path is present but doesn't itself match any exclusion rule; if
        // extractPath() genuinely checks url.path first (short-circuiting
        // before ever consulting http.target), the span must NOT be skipped
        // even though http.target alone would match.
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "GET /keep-me", SpanKind.SERVER)
                .setAttributes(Attributes.builder()
                        .put(URL_PATH_KEY, "/keep-me")
                        .put(HTTP_TARGET_KEY, "/actuator/info")
                        .build())
                .build();

        exporter.export(List.of(span));

        assertThat(publishedEvents).hasSize(1);
        assertThat(storage.getTrace(traceId)).isPresent();
    }

    @Test
    void prefersUrlPathOverHttpUrlTagWhenBothPresent() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "GET /keep-me", SpanKind.SERVER)
                .setAttributes(Attributes.builder()
                        .put(URL_PATH_KEY, "/keep-me")
                        .put(HTTP_URL_KEY, "http://localhost:8080/actuator/metrics")
                        .build())
                .build();

        exporter.export(List.of(span));

        assertThat(publishedEvents).hasSize(1);
        assertThat(storage.getTrace(traceId)).isPresent();
    }

    @Test
    void extractsPathFromHttpTargetTagWhenUrlPathAbsent() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "GET /actuator/info", SpanKind.SERVER)
                .setAttributes(Attributes.of(HTTP_TARGET_KEY, "/actuator/info"))
                .build();

        exporter.export(List.of(span));

        assertThat(publishedEvents).isEmpty();
        assertThat(storage.getTrace(traceId)).isEmpty();
    }

    @Test
    void extractsPathFromHttpUrlTagAsFallback() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "GET /actuator/metrics", SpanKind.SERVER)
                .setAttributes(Attributes.of(HTTP_URL_KEY, "http://localhost:8080/actuator/metrics?x=1"))
                .build();

        exporter.export(List.of(span));

        assertThat(publishedEvents).isEmpty();
        assertThat(storage.getTrace(traceId)).isEmpty();
    }

    /**
     * Behind a {@code server.servlet.context-path} the span's path tags carry the prefix;
     * the host's actuator spans and Peekaboot's own must be skipped exactly as at the root.
     * The span names deliberately carry no matchable route, so the path tags alone decide.
     */
    @Test
    void skipsTheSameSpansBehindAContextPath() {
        OtelSpanExporter behindContext =
                new OtelSpanExporter(eventPublisher, new PeekabootPaths("/actuator", "/app", ""));
        String traceId = "0123456789abcdef0123456789abcdef";

        behindContext.export(List.of(
                testSpanBuilder(traceId, "0000000000000001", "GET", SpanKind.SERVER)
                        .setAttributes(Attributes.of(URL_PATH_KEY, "/app/actuator/health"))
                        .build(),
                testSpanBuilder(traceId, "0000000000000002", "GET", SpanKind.SERVER)
                        .setAttributes(Attributes.of(HTTP_URL_KEY, "http://localhost:8080/app/peekaboot/api/traces"))
                        .build(),
                testSpanBuilder(traceId, "0000000000000003", "GET", SpanKind.SERVER)
                        .setAttributes(Attributes.of(URL_PATH_KEY, "/app/api/users"))
                        .build()));

        assertThat(publishedEvents).hasSize(1);
        assertThat(storedSpan(traceId).tags()).containsEntry("url.path", "/app/api/users");
    }

    @Test
    void aFailedSpanWithoutAnExceptionEventCarriesItsStatusDescriptionAsTheMessage() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "op", SpanKind.SERVER)
                .setStatus(StatusData.create(StatusCode.ERROR, "boom"))
                .build();

        exporter.export(List.of(span));

        assertThat(storedSpan(traceId).exception()).isEqualTo(new CapturedExceptionInfo(null, "boom", null));
    }

    @Test
    void aFailedSpanWithNeitherAnExceptionNorADescriptionStillFails() {
        String traceId = exportThroughTheSdk(span -> span.setStatus(StatusCode.ERROR));

        org.peekaboot.backend.tracing.event.SpanData stored = storedSpan(traceId);
        assertThat(stored.hasError()).isTrue();
        assertThat(stored.exception()).isEqualTo(new CapturedExceptionInfo(null, null, null));
    }

    /**
     * Micrometer's OTel bridge records a thrown exception as an {@code exception} event, which
     * the SDK fills with the class, the message and the whole stack trace.
     */
    @Test
    void capturesTheRecordedExceptionWithItsStackTrace() {
        IllegalStateException thrown = new IllegalStateException("pool exhausted");
        String traceId = exportThroughTheSdk(span -> {
            span.recordException(thrown);
            span.setStatus(StatusCode.ERROR, "pool exhausted");
        });

        CapturedExceptionInfo exception = storedSpan(traceId).exception();
        assertThat(exception.type()).isEqualTo("java.lang.IllegalStateException");
        assertThat(exception.message()).isEqualTo("pool exhausted");
        assertThat(exception.stackTrace().lines().toList())
                .startsWith("java.lang.IllegalStateException: pool exhausted")
                .anySatisfy(line -> assertThat(line)
                        .startsWith("\tat " + OtelSpanExporterTest.class.getName()
                                + ".capturesTheRecordedExceptionWithItsStackTrace("));
    }

    /** The bridge describes the status with the same message; only an application overriding the description makes them differ. */
    @Test
    void takesTheMessageFromTheRecordedExceptionOverTheStatusDescription() {
        IllegalStateException thrown = new IllegalStateException("pool exhausted");
        String traceId = exportThroughTheSdk(span -> {
            span.recordException(thrown);
            span.setStatus(StatusCode.ERROR, "described by the app");
        });

        assertThat(storedSpan(traceId).exception().message()).isEqualTo("pool exhausted");
    }

    @Test
    void fallsBackToTheStatusDescriptionForAnExceptionWithoutAMessage() {
        IllegalStateException thrown = new IllegalStateException();
        String traceId = exportThroughTheSdk(span -> {
            span.recordException(thrown);
            span.setStatus(StatusCode.ERROR, "described by the app");
        });

        CapturedExceptionInfo exception = storedSpan(traceId).exception();
        assertThat(exception.type()).isEqualTo("java.lang.IllegalStateException");
        assertThat(exception.message()).isEqualTo("described by the app");
    }

    @Test
    void capsAnExceptionMessage() {
        String message = "x".repeat(CapturedText.MAX_LENGTH + 7);
        String traceId = exportThroughTheSdk(span -> {
            span.recordException(new IllegalStateException(message));
            span.setStatus(StatusCode.ERROR, "described by the app");
        });

        assertThat(storedSpan(traceId).exception().message())
                .isEqualTo(CapturedText.cap(message))
                .endsWith("x... 7 characters omitted");
    }

    @Test
    void capsAStatusDescriptionThatStandsInForTheMessage() {
        String description = "x".repeat(CapturedText.MAX_LENGTH + 7);
        String traceId = exportThroughTheSdk(span -> span.setStatus(StatusCode.ERROR, description));

        assertThat(storedSpan(traceId).exception().message())
                .isEqualTo(CapturedText.cap(description))
                .endsWith("x... 7 characters omitted");
    }

    /** A handled exception an application records for the record does not fail the span. */
    @Test
    void anExceptionRecordedOnASpanThatDidNotFailIsNotItsError() {
        IllegalStateException handled = new IllegalStateException("handled");
        String traceId = exportThroughTheSdk(span -> span.recordException(handled));

        org.peekaboot.backend.tracing.event.SpanData stored = storedSpan(traceId);
        assertThat(stored.exception()).isNull();
        assertThat(stored.hasError()).isFalse();
    }

    /** A StackOverflowError's trace runs to 1024 frames; a span keeps no more of it than a logged one does. */
    @Test
    void capsAStackTraceAtTheLinesALoggedOneKeeps() {
        IllegalStateException deep = new IllegalStateException("too deep");
        StackTraceElement[] frames = new StackTraceElement[1500];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = new StackTraceElement("com.example.Recursor", "recurse", "Recursor.java", i);
        }
        deep.setStackTrace(frames);
        String traceId = exportThroughTheSdk(span -> {
            span.recordException(deep);
            span.setStatus(StatusCode.ERROR);
        });

        List<String> lines =
                storedSpan(traceId).exception().stackTrace().lines().toList();
        assertThat(lines).hasSize(CapturedStackTraces.MAX_LINES + 1);
        assertThat(lines.getLast()).isEqualTo("... 501 lines omitted");
    }

    @Test
    void extractsParentSpanIdWhenParentContextIsValid() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String parentSpanId = "aaaaaaaaaaaaaaaa";
        SpanContext parentContext =
                SpanContext.create(traceId, parentSpanId, TraceFlags.getSampled(), TraceState.getDefault());
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "op", SpanKind.SERVER)
                .setParentSpanContext(parentContext)
                .build();

        exporter.export(List.of(span));

        org.peekaboot.backend.tracing.event.SpanData stored = storedSpan(traceId);
        assertThat(stored.parentId()).isEqualTo(parentSpanId);
        assertThat(stored.remoteParent()).isFalse();
    }

    @Test
    void marksAParentPropagatedFromAnotherProcessAsRemote() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanContext caller = SpanContext.createFromRemoteParent(
                traceId, "aaaaaaaaaaaaaaaa", TraceFlags.getSampled(), TraceState.getDefault());
        exporter.export(List.of(testSpanBuilder(traceId, "0000000000000001", "GET /persons", SpanKind.SERVER)
                .setParentSpanContext(caller)
                .build()));

        assertThat(storedSpan(traceId).remoteParent()).isTrue();
    }

    @Test
    void extractsAttributesAsTags() {
        String traceId = "0123456789abcdef0123456789abcdef";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "op", SpanKind.SERVER)
                .setAttributes(Attributes.of(AttributeKey.stringKey("db.system"), "postgresql"))
                .build();

        exporter.export(List.of(span));

        org.peekaboot.backend.tracing.event.SpanData stored = storedSpan(traceId);
        assertThat(stored.tags()).containsEntry("db.system", "postgresql");
    }

    @Test
    void capsATagValue() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String value = "x".repeat(CapturedText.MAX_LENGTH + 7);
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "op", SpanKind.SERVER)
                .setAttributes(Attributes.of(AttributeKey.stringKey("http.response.body"), value))
                .build();

        exporter.export(List.of(span));

        assertThat(storedSpan(traceId).tags().get("http.response.body"))
                .isEqualTo(CapturedText.cap(value))
                .endsWith("x... 7 characters omitted");
    }

    /** The tag is JSON that its writer bounds; a cut would cost the statement every parameter. */
    @Test
    void leavesTheBindParametersTagUncut() {
        String traceId = "0123456789abcdef0123456789abcdef";
        String parameters = "[[\"'" + "x".repeat(20_000 - 8) + "'\"]]";
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "query", SpanKind.CLIENT)
                .setAttributes(Attributes.of(AttributeKey.stringKey(QueryParameterTags.PARAMETERS_TAG), parameters))
                .build();

        exporter.export(List.of(span));

        assertThat(storedSpan(traceId).tags()).containsEntry(QueryParameterTags.PARAMETERS_TAG, parameters);
    }

    @Test
    void extractsEventsFromSpanData() {
        String traceId = "0123456789abcdef0123456789abcdef";
        // A fixed, realistic epoch-nanos value (not System.nanoTime(), which is
        // an arbitrary monotonic reading unrelated to wall-clock time) so the
        // converted Instant can be asserted precisely, actually exercising
        // OtelSpanExporter's private nanosToInstant() conversion.
        Instant eventInstant = Instant.parse("2024-01-15T10:00:00.500Z");
        long eventNanos = eventInstant.getEpochSecond() * 1_000_000_000L + eventInstant.getNano();
        EventData event = EventData.create(eventNanos, "cache-miss", Attributes.empty());
        SpanData span = testSpanBuilder(traceId, "0000000000000001", "op", SpanKind.SERVER)
                .setEvents(List.of(event))
                .build();

        exporter.export(List.of(span));

        org.peekaboot.backend.tracing.event.SpanData stored = storedSpan(traceId);
        assertThat(stored.events()).hasSize(1);
        assertThat(stored.events().getFirst().name()).isEqualTo("cache-miss");
        assertThat(stored.events().getFirst().timestamp()).isEqualTo(eventInstant);
    }

    /** Micrometer's Span.Kind has no INTERNAL; a null kind is what classifies a root as INTERNAL downstream. */
    @ParameterizedTest
    @CsvSource({"CLIENT, CLIENT", "SERVER, SERVER", "PRODUCER, PRODUCER", "CONSUMER, CONSUMER", "INTERNAL,"})
    void mapsEachSpanKindToItsMicrometerKind(SpanKind otelKind, io.micrometer.tracing.Span.Kind expected) {
        String traceId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa1";
        SpanData span =
                testSpanBuilder(traceId, "0000000000000001", "op", otelKind).build();

        exporter.export(List.of(span));

        assertThat(storedSpan(traceId).kind()).isEqualTo(expected);
    }

    /**
     * Looks up the spans stored for {@code traceId}. Named to disambiguate from the imported
     * OTel {@link SpanData}: the store's own {@code SpanData} record must stay fully qualified
     * at every call site regardless, but this centralizes the lookup expression itself.
     */
    private List<org.peekaboot.backend.tracing.event.SpanData> storedSpans(String traceId) {
        return storage.getTrace(traceId).orElseThrow().snapshot().spans();
    }

    private org.peekaboot.backend.tracing.event.SpanData storedSpan(String traceId) {
        return storedSpans(traceId).getFirst();
    }

    private static SpanData createTestSpan(String traceId, String spanId, String name, SpanKind kind) {
        return testSpanBuilder(traceId, spanId, name, kind).build();
    }

    /** The server span of a request on an excluded prefix; a test sets its parent. */
    private static TestSpanData.Builder healthCheck(String traceId, String spanId) {
        return testSpanBuilder(traceId, spanId, "GET /actuator/health", SpanKind.SERVER)
                .setAttributes(Attributes.of(URL_PATH_KEY, "/actuator/health"));
    }

    /** The root server span of a request the static resource handler answered with {@code status}. */
    private static SpanData staticAsset(String traceId, String spanId, String status) {
        return testSpanBuilder(traceId, spanId, "GET /**", SpanKind.SERVER)
                .setAttributes(Attributes.of(
                        URL_PATH_KEY, "/fixtures/static-asset.css", STATUS_KEY, status, STATIC_RESOURCE_KEY, "true"))
                .build();
    }

    /** A finished one-second span from {@code test-service}, started 2026-01-01T00:00:00Z; a test sets what it asserts on. */
    private static TestSpanData.Builder testSpanBuilder(String traceId, String spanId, String name, SpanKind kind) {
        return TestSpanData.builder()
                .setSpanContext(SpanContext.create(traceId, spanId, TraceFlags.getSampled(), TraceState.getDefault()))
                .setName(name)
                .setKind(kind)
                .setStartEpochNanos(START_NANOS)
                .setEndEpochNanos(START_NANOS + 1_000_000_000L)
                .setHasEnded(true)
                .setStatus(StatusData.ok())
                .setResource(Resource.create(Attributes.of(SERVICE_NAME_KEY, "test-service")))
                .setInstrumentationScopeInfo(InstrumentationScopeInfo.create("test"));
    }

    /** Runs one span through the real SDK into the exporter; returns its trace id. */
    private String exportThroughTheSdk(java.util.function.Consumer<io.opentelemetry.api.trace.Span> body) {
        try (SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build()) {
            io.opentelemetry.api.trace.Span span =
                    provider.get("test").spanBuilder("op").startSpan();
            body.accept(span);
            span.end();
            return span.getSpanContext().getTraceId();
        }
    }
}
