package org.peekaboot.benchmarks.jmh;

import ch.qos.logback.classic.LoggerContext;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.peekaboot.backend.tracing.bridge.otel.OtelSpanExporter;
import org.peekaboot.backend.tracing.capture.PeekabootLogbackAppender;
import org.peekaboot.backend.tracing.digest.ErrorDigest;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.slf4j.LoggerFactory;

/**
 * {@link OtelSpanExporter} into the in-memory store, per batch the SDK hands it. The batches are a request's lone
 * server span, and a PetClinic page's trace of twenty, a server span over one connection that runs nine queries.
 * The third batch is a failed request's three spans, each recording the same exception, with the ERROR line the
 * appender captured under the innermost.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(2)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@State(Scope.Thread)
public class SpanExportBenchmark {

    /** More than the store's default 1,000 traces, so each export opens a new trace, as in a running application. */
    private static final int TRACES = 2048;

    private static final int QUERIES = 9;

    private static final String DATA_SOURCE = "dataSource";

    private final TraceCapture capture = new TraceCapture();
    private final List<List<SpanData>> loneSpans = new ArrayList<>(TRACES);
    private final List<List<SpanData>> pageTraces = new ArrayList<>(TRACES);
    private final List<FailedRequest> failedTraces = new ArrayList<>(TRACES);
    private int next;

    private OtelSpanExporter exporter;
    private PeekabootLogbackAppender appender;

    @Setup
    public void setUp() {
        exporter = capture.otelSpanExporter();
        Tracer tracer = SdkTracing.tracer();
        for (int i = 0; i < TRACES; i++) {
            loneSpans.add(List.of(SdkTracing.ended(serverSpan(tracer))));
            pageTraces.add(pageTrace(tracer));
        }
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        appender = capture.logbackAppender(loggerContext);
        OwnerLogEvents events = new OwnerLogEvents(loggerContext);
        for (int i = 0; i < TRACES; i++) {
            failedTraces.add(FailedRequest.of(tracer, events));
        }
    }

    @TearDown
    public void tearDown() {
        appender.stop();
    }

    @Benchmark
    public void exportOneSpan() {
        next = (next + 1) & (TRACES - 1);
        exporter.export(loneSpans.get(next));
    }

    @Benchmark
    public void exportTwentySpanTrace() {
        next = (next + 1) & (TRACES - 1);
        exporter.export(pageTraces.get(next));
    }

    @Benchmark
    public void exportFailedTrace() {
        next = (next + 1) & (TRACES - 1);
        FailedRequest request = failedTraces.get(next);
        appender.doAppend(request.line());
        exporter.export(request.spans());
    }

    InMemoryTraceStore store() {
        return capture.store();
    }

    ErrorDigest errorDigest() {
        return capture.errorDigest();
    }

    /** Twenty spans in the order the SDK exports them: each span after every span it encloses. */
    private static List<SpanData> pageTrace(Tracer tracer) {
        List<SpanData> trace = new ArrayList<>();
        Span server = serverSpan(tracer);
        Span connection = childOf(server, tracer, "connection").startSpan();
        for (int i = 0; i < QUERIES; i++) {
            trace.add(SdkTracing.ended(childOf(connection, tracer, "query")
                    .setAttribute(
                            "jdbc.query[0]", "select o.id, o.first_name, o.last_name from owners o where o.id = ?")
                    .setAttribute("peekaboot.db.product", "POSTGRESQL")
                    .startSpan()));
            trace.add(SdkTracing.ended(childOf(connection, tracer, "result-set")
                    .setAttribute("jdbc.row-count", "1")
                    .startSpan()));
        }
        trace.add(SdkTracing.ended(connection));
        trace.add(SdkTracing.ended(server));
        return trace;
    }

    /** With the tags Boot's default {@code http.server.requests} convention puts on the span. */
    private static Span serverSpan(Tracer tracer) {
        return tracer.spanBuilder("http get /owners/{ownerId}")
                .setNoParent()
                .setSpanKind(SpanKind.SERVER)
                .setAttribute("exception", "none")
                .setAttribute("method", "GET")
                .setAttribute("outcome", "SUCCESS")
                .setAttribute("status", "200")
                .setAttribute("uri", "/owners/{ownerId}")
                .setAttribute("http.url", "/owners/1")
                .startSpan();
    }

    private static SpanBuilder childOf(Span parent, Tracer tracer, String name) {
        return tracer.spanBuilder(name)
                .setParent(Context.root().with(parent))
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute("jdbc.datasource.name", DATA_SOURCE);
    }
}
