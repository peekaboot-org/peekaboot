package org.peekaboot.benchmarks.jmh;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.opentelemetry.api.trace.TraceId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.peekaboot.backend.tracing.store.TraceDataBundle;

/**
 * Each benchmark, run once, leaves what the hook's real path leaves. A benchmark whose setup lets the
 * hook return early would measure nothing, and these assertions fail for it.
 */
class HotPathBenchmarksTest {

    @Test
    void theFilterCapturesTheRequestUnderTheActiveSpan() throws Exception {
        RequestCaptureBenchmark benchmark = new RequestCaptureBenchmark();
        benchmark.setUp();

        benchmark.withFilter();

        TraceDataBundle trace = onlyTrace(benchmark.store().storedTraces());
        assertThat(benchmark.ownerSearch().response().getHeader("Server-Timing"))
                .contains(trace.traceId());
        RequestCompletedEvent request = trace.request();
        assertThat(request.path()).isEqualTo("/owners");
        assertThat(request.queryParams()).containsOnlyKeys("lastName", "page");
        assertThat(request.controllerMethod()).isEqualTo("service");
        assertThat(request.requestHeaders())
                .containsOnlyKeys(
                        "Host",
                        "User-Agent",
                        "Accept",
                        "Accept-Language",
                        "Accept-Encoding",
                        "Referer",
                        "Connection",
                        "Cookie",
                        "Upgrade-Insecure-Requests",
                        "Sec-Fetch-Dest",
                        "Sec-Fetch-Mode",
                        "Sec-Fetch-Site")
                .containsEntry("Cookie", "******")
                .containsEntry("Sec-Fetch-Mode", "navigate");
    }

    @Test
    void theChainAloneCapturesNothing() throws Exception {
        RequestCaptureBenchmark benchmark = new RequestCaptureBenchmark();
        benchmark.setUp();

        benchmark.chainOnly();

        assertThat(benchmark.store().storedTraces()).isEmpty();
        assertThat(benchmark.ownerSearch().response().getContentAsString()).contains("Davis");
    }

    @Test
    void thePlainLineLandsInItsTrace() {
        LogCaptureBenchmark benchmark = new LogCaptureBenchmark();
        benchmark.setUp();

        benchmark.plainEvent();

        LogCapturedEvent line = onlyLine(onlyTrace(benchmark.store().storedTraces()));
        assertThat(line.level()).isEqualTo("INFO");
        assertThat(line.message()).isEqualTo("Found 3 owners for last name Davis");
        assertThat(line.stackTrace()).isNull();
    }

    @Test
    void theFailedLineLandsInItsTraceWithItsStackTrace() {
        LogCaptureBenchmark benchmark = new LogCaptureBenchmark();
        benchmark.setUp();

        benchmark.eventWithException();

        LogCapturedEvent line = onlyLine(onlyTrace(benchmark.store().storedTraces()));
        assertThat(line.level()).isEqualTo("ERROR");
        assertThat(line.stackTrace()).startsWith("java.lang.IllegalStateException: Owner 42 not found");
        assertThat(line.stackTrace().lines().filter(frame -> frame.startsWith("\tat ")))
                .hasSize(60);
    }

    @Test
    void theMaskedStatementKeepsNoLiteral() {
        QueryMaskingBenchmark benchmark = new QueryMaskingBenchmark();
        benchmark.setUp();

        Observation.Context query = benchmark.maskSelect();

        assertThat(query.getHighCardinalityKeyValue("jdbc.query[0]"))
                .isEqualTo(KeyValue.of(
                        "jdbc.query[0]",
                        "select o.id, o.first_name, o.last_name from owners o"
                                + " where o.last_name = ? and o.id in (?, ?)"));
    }

    @Test
    void oneSpanIsStored() {
        SpanExportBenchmark benchmark = new SpanExportBenchmark();
        benchmark.setUp();

        benchmark.exportOneSpan();

        assertThat(onlyTrace(benchmark.store().storedTraces()).snapshot().spans())
                .hasSize(1);
    }

    @Test
    void twentySpansAreStoredUnderOneTrace() {
        SpanExportBenchmark benchmark = new SpanExportBenchmark();
        benchmark.setUp();

        benchmark.exportTwentySpanTrace();

        assertThat(onlyTrace(benchmark.store().storedTraces()).snapshot().spans())
                .hasSize(20);
    }

    @Test
    void theFailedTraceIsDigestedWithItsErrorLine() {
        SpanExportBenchmark benchmark = new SpanExportBenchmark();
        benchmark.setUp();

        benchmark.exportFailedTrace();

        TraceDataBundle trace = onlyTrace(benchmark.store().storedTraces());
        assertThat(trace.snapshot().spans()).hasSize(3);
        assertThat(trace.completeAndFailed()).isTrue();
        assertThat(onlyLine(trace).level()).isEqualTo("ERROR");
        assertThat(benchmark.errorDigest().entries()).hasSize(1);
    }

    private static TraceDataBundle onlyTrace(List<TraceDataBundle> traces) {
        assertThat(traces).hasSize(1);
        // A no-op tracer's spans carry the all-zero id, and the hooks would capture under it all the same.
        assertThat(TraceId.isValid(traces.getFirst().traceId())).isTrue();
        return traces.getFirst();
    }

    private static LogCapturedEvent onlyLine(TraceDataBundle trace) {
        List<LogCapturedEvent> logs = trace.capturedLogs().logs();
        assertThat(logs).hasSize(1);
        assertThat(logs.getFirst().traceId()).isEqualTo(trace.traceId());
        return logs.getFirst();
    }
}
