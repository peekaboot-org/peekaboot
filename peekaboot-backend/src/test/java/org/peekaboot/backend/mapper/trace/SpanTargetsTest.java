package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.peekaboot.backend.testsupport.Spans.jdbcConnection;
import static org.peekaboot.backend.testsupport.Spans.jdbcQuery;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.api.TraceView;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.TraceResource;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.systems.config.HttpService;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;

/** The name of the system each served span called, which is the Systems tab's name for it and never a path. */
class SpanTargetsTest {

    private static final Instant EARLIER_RUN = Instant.parse("2026-12-30T08:00:00Z");
    private static final Instant THIS_RUN = Instant.parse("2026-12-30T09:00:00Z");
    private static final String PROFILE_URL = "http://profile.internal:8080/profiles/7";

    private final InMemoryTraceStore store = TraceStores.withDefaults();
    private final TraceResources resources = new TraceResources(
            new MaskingEngine(),
            SqlFormatter.NONE,
            new PeekabootTracingProperties(),
            new StackTraceRules(List.of(), List.of()),
            CallTargets.NONE,
            catalogues());

    private SystemCatalogues catalogues() {
        DeclaredSystems declared = new DeclaredSystems(
                List::of,
                () -> null,
                () -> List.of(new HttpService(
                        "app.profile-service.url",
                        "http",
                        "profile.internal",
                        8080,
                        List.of(),
                        "http://profile.internal:8080")),
                List::of,
                () -> 0);
        declared.markReady();
        Map<SystemKey, SystemDetails> seen =
                Map.of(SystemKey.sqlPool("orders-db"), SystemDetails.empty().withPool("orders-db"));
        return new SystemCatalogues(declared, new SpanSystems(new MaskingEngine()), () -> seen, () -> store);
    }

    private void addARequestCallingEverySystem() {
        store.addSpan(span("root")
                .in("t1")
                .named("GET /orders")
                .kind(Span.Kind.SERVER)
                .tag("http.method", "GET")
                .at(0, 100)
                .order(1)
                .build());
        store.addSpan(jdbcQuery("query", "SELECT 1")
                .in("t1")
                .parent("root")
                .tag("jdbc.datasource.pool", "orders-db")
                .at(10, 20)
                .order(2)
                .build());
        store.addSpan(jdbcConnection("connection")
                .in("t1")
                .parent("root")
                .tag("jdbc.datasource.pool", "orders-db")
                .at(5, 30)
                .order(3)
                .build());
        store.addSpan(span("call")
                .in("t1")
                .parent("root")
                .named("http get")
                .kind(Span.Kind.CLIENT)
                .tag("http.url", PROFILE_URL)
                .tag("http.method", "GET")
                .at(40, 30)
                .order(4)
                .build());
        store.addSpan(span("work").in("t1").parent("root").at(80, 10).order(5).build());
    }

    private static Map<String, String> targetsBySpan(TraceResource trace) {
        Map<String, String> targets = new LinkedHashMap<>();
        List<SpanNode> pending = new ArrayList<>(List.of(trace.data().rootSpan()));
        while (!pending.isEmpty()) {
            SpanNode node = pending.removeFirst();
            targets.put(node.spanId(), node.target());
            pending.addAll(node.children());
        }
        return targets;
    }

    private Map<String, String> servedTargets() {
        return targetsBySpan(resources.trace(store.getTrace("t1").orElseThrow()));
    }

    @Test
    void aStatementsTargetIsItsDataSourceName() {
        addARequestCallingEverySystem();

        assertThat(servedTargets()).containsEntry("query", "orders-db");
    }

    @Test
    void aConnectionRowTargetsItsDataSource() {
        addARequestCallingEverySystem();

        assertThat(servedTargets()).containsEntry("connection", "orders-db");
    }

    @Test
    void anOutgoingCallTargetsItsServiceNameOnly() {
        addARequestCallingEverySystem();

        assertThat(servedTargets()).containsEntry("call", "profile-service");
    }

    @Test
    void aSpanCallingNoSystemHasNoTarget() {
        addARequestCallingEverySystem();

        assertThat(servedTargets()).containsEntry("work", null).containsEntry("root", null);
    }

    @Test
    void aSummaryCarriesNoTargets() {
        addARequestCallingEverySystem();

        TraceResource summary = resources.row(store.getTrace("t1").orElseThrow(), null, TraceView.SUMMARY);

        assertThat(summary.data()).isNull();
        assertThat(summary.summary().hotspots()).isNotEmpty().allMatch(hotspot -> hotspot.target() == null);
    }

    @Test
    void aFullViewsHotspotsNameTheSystemTheirSpanCalled() {
        addARequestCallingEverySystem();

        TraceResource full = resources.trace(store.getTrace("t1").orElseThrow());

        assertThat(full.summary().hotspots())
                .extracting(TraceSummary.Hotspot::spanId, TraceSummary.Hotspot::target)
                .contains(tuple("call", "profile-service"));
    }

    @Test
    void anEndedRunsTargetsIgnoreTheConfiguration() {
        store.beginRun(EARLIER_RUN);
        addARequestCallingEverySystem();
        store.beginRun(THIS_RUN);

        assertThat(servedTargets()).containsEntry("call", "profile.internal:8080");
    }
}
