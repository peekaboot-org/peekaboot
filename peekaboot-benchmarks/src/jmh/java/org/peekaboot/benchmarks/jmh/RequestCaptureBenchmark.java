package org.peekaboot.benchmarks.jmh;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.peekaboot.backend.tracing.capture.RequestCaptureFilter;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;

/**
 * {@link RequestCaptureFilter} on PetClinic's {@link OwnerSearch}, each request under its own server span. The
 * filter's cost is {@link #withFilter} less {@link #chainOnly}.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(2)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@State(org.openjdk.jmh.annotations.Scope.Thread)
public class RequestCaptureBenchmark {

    /** More than the store's default 1,000 traces, so each request opens a new trace, as in a running application. */
    private static final int SERVER_SPANS = 2048;

    private final TraceCapture capture = new TraceCapture();
    private final Span[] serverSpans = new Span[SERVER_SPANS];
    private int next;

    private RequestCaptureFilter filter;
    private OwnerSearch ownerSearch;

    @Setup
    public void setUp() throws NoSuchMethodException {
        Tracer tracer = SdkTracing.tracer();
        filter = capture.requestCaptureFilter(SdkTracing.micrometerTracer(tracer));
        for (int i = 0; i < SERVER_SPANS; i++) {
            serverSpans[i] = tracer.spanBuilder("http get /owners")
                    .setSpanKind(SpanKind.SERVER)
                    .startSpan();
        }
        ownerSearch = new OwnerSearch();
    }

    @Benchmark
    public void withFilter() throws IOException, ServletException {
        try (Scope _ = nextRequest().makeCurrent()) {
            filter.doFilter(ownerSearch.request(), ownerSearch.response(), ownerSearch.chain());
        }
    }

    @Benchmark
    public void chainOnly() throws IOException, ServletException {
        try (Scope _ = nextRequest().makeCurrent()) {
            ownerSearch.chain().doFilter(ownerSearch.request(), ownerSearch.response());
        }
    }

    /** The server span Boot's observation filter would make current for the next request. */
    private Span nextRequest() {
        ownerSearch.reset();
        next = (next + 1) & (SERVER_SPANS - 1);
        return serverSpans[next];
    }

    InMemoryTraceStore store() {
        return capture.store();
    }

    OwnerSearch ownerSearch() {
        return ownerSearch;
    }
}
