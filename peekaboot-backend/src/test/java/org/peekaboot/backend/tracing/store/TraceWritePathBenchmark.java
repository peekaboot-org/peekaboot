package org.peekaboot.backend.tracing.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.jdbcDuplicate;
import static org.peekaboot.backend.testsupport.Spans.jdbcQuery;
import static org.peekaboot.backend.testsupport.Spans.span;
import static org.peekaboot.backend.tracing.store.UnstoredBundles.UNFILED;
import static org.peekaboot.backend.tracing.store.UnstoredBundles.bundle;

import io.micrometer.tracing.Span;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.event.SpanData;

/**
 * Write-path benchmark harness for the deduplicating span cap: the cap counts real spans
 * only, so double-instrumented duplicates are folded away before it is checked.
 *
 * <p>Deduplicating inside {@link TraceDataBundle#addSpan} puts extra work on every
 * exported span's hot write path. This measures that cost directly rather than asserting a
 * number with nothing behind it: it replays the same large, N+1-shaped synthetic trace
 * through two write paths -
 *
 * <ul>
 *   <li>{@code timeAppendAndTrim} - the baseline: a plain list append plus a trim once the
 *       cap is exceeded, no deduplication;</li>
 *   <li>{@code timeFoldOnInsertion} - {@link TraceDataBundle#addSpan}, which folds duplicates
 *       away before the cap is ever checked.</li>
 * </ul>
 *
 * <p>Both run against the identical raw span sequence and the identical cap, isolating the
 * cost of the fold logic itself.
 *
 * <p>Not picked up by Surefire's default include patterns (<code>**&#47;*Test.java</code> etc.) -
 * wall-clock measurement has no place in the pristine, deterministic default test run. Run it
 * on demand:
 *
 * <pre>mvn -pl peekaboot-backend test -Dtest=TraceWritePathBenchmark</pre>
 *
 * <p>Numbers vary by machine and JIT warmup.
 */
@SuppressWarnings("PMD.ClassNamingConventions") // run on demand, so deliberately not named *Test
class TraceWritePathBenchmark {

    /** 500 real queries -&gt; 1001 raw spans (each query doubled, plus the root): roughly a
     * 1000-span pre-dedup trace at the default cap. */
    private static final int REAL_QUERY_COUNT = 500;
    // Comfortably above REAL_QUERY_COUNT + 1 (the queries plus the root span) so the cap
    // itself never truncates this trace - the benchmark measures the fold-on-insertion
    // dedup cost, not cap-eviction cost, which is a separate, already-tested concern.
    private static final int CAP = 600;
    private static final int WARMUP_ITERATIONS = 20;
    private static final int MEASURED_ITERATIONS = 50;
    private static final String TRACE_ID = "bench-trace";

    @Test
    void reportsWritePathThroughputWithAndWithoutWriteTimeDeduplication() {
        List<SpanData> rawSpans = buildNPlusOneShapedTrace(REAL_QUERY_COUNT);
        assertThat(rawSpans).hasSize(REAL_QUERY_COUNT * 2 + 1);

        // Correctness sanity check alongside the timing: the fold must still remove every
        // duplicate, leaving exactly the real spans (TraceDataBundleTest and
        // InMemoryTraceStoreTest cover this in depth; this is a cheap guard against the
        // benchmark silently drifting from what the fold logic actually does).
        TraceDataBundle sanityBundle = bundle("bench-sanity", CAP, Integer.MAX_VALUE);
        rawSpans.forEach(span -> sanityBundle.addSpan(span, UNFILED));
        assertThat(sanityBundle.snapshot().spans()).hasSize(REAL_QUERY_COUNT + 1);
        assertThat(sanityBundle.snapshot().droppedSpans()).isZero();

        for (int i = 0; i < WARMUP_ITERATIONS; i++) {
            timeAppendAndTrim(rawSpans, CAP);
            timeFoldOnInsertion(rawSpans, CAP);
        }

        long baselineTotalNanos = 0;
        long foldTotalNanos = 0;
        for (int i = 0; i < MEASURED_ITERATIONS; i++) {
            baselineTotalNanos += timeAppendAndTrim(rawSpans, CAP);
            foldTotalNanos += timeFoldOnInsertion(rawSpans, CAP);
        }

        double baselineAvgMs = baselineTotalNanos / (double) MEASURED_ITERATIONS / 1_000_000.0;
        double foldAvgMs = foldTotalNanos / (double) MEASURED_ITERATIONS / 1_000_000.0;
        double baselineNsPerSpan = baselineTotalNanos / (double) (MEASURED_ITERATIONS * rawSpans.size());
        double foldNsPerSpan = foldTotalNanos / (double) (MEASURED_ITERATIONS * rawSpans.size());

        System.out.println("=== TraceWritePathBenchmark (" + rawSpans.size() + " raw spans/trace, "
                + MEASURED_ITERATIONS + " measured iterations, cap=" + CAP + ") ===");
        System.out.printf(
                "append + trim, no dedup:                   %.3f ms/trace, %.1f ns/span%n",
                baselineAvgMs, baselineNsPerSpan);
        System.out.printf(
                "fold-on-insertion dedup:                   %.3f ms/trace, %.1f ns/span%n", foldAvgMs, foldNsPerSpan);
        System.out.printf(
                "overhead added by write-time dedup:        %.3f ms/trace (%.2fx)%n",
                foldAvgMs - baselineAvgMs, foldAvgMs / baselineAvgMs);
    }

    private static long timeAppendAndTrim(List<SpanData> spans, int cap) {
        // The baseline a cap without deduplication costs: unconditional append, trim the
        // oldest entries once the cap is exceeded.
        List<SpanData> store = new ArrayList<>();
        long start = System.nanoTime();
        for (SpanData span : spans) {
            store.add(span);
            if (store.size() > cap) {
                store.subList(0, store.size() - cap).clear();
            }
        }
        long elapsed = System.nanoTime() - start;
        if (store.isEmpty()) {
            throw new AssertionError("unreachable - keeps the store live across the JIT's dead-code elimination");
        }
        return elapsed;
    }

    private static long timeFoldOnInsertion(List<SpanData> spans, int cap) {
        TraceDataBundle bundle = bundle(TRACE_ID, cap, Integer.MAX_VALUE);
        long start = System.nanoTime();
        for (SpanData span : spans) {
            bundle.addSpan(span, UNFILED);
        }
        long elapsed = System.nanoTime() - start;
        if (bundle.snapshot().spans().isEmpty()) {
            throw new AssertionError("unreachable - keeps the bundle live across the JIT's dead-code elimination");
        }
        return elapsed;
    }

    /** One root span plus {@code realQueryCount} query spans, each immediately preceded in
     * the returned list by its double-instrumented duplicate - the arrival order the OTel
     * BatchSpanProcessor actually produces (see {@link TraceDataBundle}'s class Javadoc). */
    private static List<SpanData> buildNPlusOneShapedTrace(int realQueryCount) {
        List<SpanData> spans = new ArrayList<>(realQueryCount * 2 + 1);
        String rootId = "root";
        for (int i = 0; i < realQueryCount; i++) {
            long duplicateOrder = 2L * i + 1;
            String realId = "q" + i;
            String sql = "SELECT * FROM order_line WHERE order_id = " + i;
            spans.add(jdbcDuplicate("dup" + i, realId, sql)
                    .in(TRACE_ID)
                    .at(duplicateOrder, 1)
                    .order(duplicateOrder)
                    .build());
            spans.add(jdbcQuery(realId, sql)
                    .in(TRACE_ID)
                    .parent(rootId)
                    .at(duplicateOrder + 1, 1)
                    .order(duplicateOrder + 1)
                    .build());
        }
        spans.add(span(rootId)
                .in(TRACE_ID)
                .named("GET /orders")
                .kind(Span.Kind.SERVER)
                .at(0, realQueryCount)
                .tags(Map.of("http.method", "GET", "http.target", "/orders"))
                .order(2L * realQueryCount + 1)
                .build());
        return spans;
    }
}
