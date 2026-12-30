package org.peekaboot.backend.systems;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.config.HttpService;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;

class SystemCataloguesTest {

    private static final Instant EARLIER_RUN = Instant.parse("2026-12-30T08:00:00Z");
    private static final Instant THIS_RUN = Instant.parse("2026-12-30T09:00:00Z");
    private static final SystemKey ORDERS = SystemKey.sqlPool("orders-db");

    private final InMemoryTraceStore store = new InMemoryTraceStore(new PeekabootTracingProperties());

    private SystemCatalogues catalogues(Map<SystemKey, SystemDetails> seenThisRun) {
        DeclaredSystems declared = new DeclaredSystems(
                () -> List.of(() ->
                        List.of(new DeclaredSystem(ORDERS, SystemDetails.empty().withPool("orders-db")))),
                () -> null,
                () -> List.of(new HttpService(
                        "app.billing.url",
                        "http",
                        "billing.internal",
                        8080,
                        List.of(),
                        "http://billing.internal:8080")),
                List::of,
                () -> 0);
        declared.markReady();
        return new SystemCatalogues(declared, new SpanSystems(new MaskingEngine()), () -> seenThisRun, () -> store);
    }

    private static SpanData root(String traceId) {
        return Spans.span("root-" + traceId).in(traceId).named("GET /x").build();
    }

    private static SpanData call(String traceId, String url) {
        return Spans.span("call-" + traceId)
                .in(traceId)
                .parent("root-" + traceId)
                .kind(Span.Kind.CLIENT)
                .tag("http.url", url)
                .build();
    }

    private void storeTraceOfAnEndedRun(String traceId, String url) {
        store.beginRun(EARLIER_RUN);
        store.addSpan(call(traceId, url));
        store.addSpan(root(traceId));
        store.beginRun(THIS_RUN);
    }

    @Test
    void anEndedRunsCatalogueComesFromItsTracesAlone() {
        storeTraceOfAnEndedRun("t1", "http://billing.internal:8080/invoices");
        SystemCatalogues catalogues = catalogues(Map.of());

        SystemCatalogue ended = catalogues.perRequest().forRun(EARLIER_RUN, true);

        assertThat(ended.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.name()).isEqualTo("billing.internal:8080");
            assertThat(entry.key()).isEqualTo(SystemKey.httpOrigin("http://billing.internal:8080"));
            assertThat(entry.declared()).isFalse();
        });
        assertThat(catalogues.configurationFor(true)).isSameAs(SystemConfiguration.NONE);
    }

    @Test
    void anEndedRunsCatalogueIgnoresTheTracesOfOtherRuns() {
        storeTraceOfAnEndedRun("t1", "http://billing.internal:8080/invoices");
        store.addSpan(call("t2", "http://other.internal:9000/x"));
        store.addSpan(root("t2"));

        SystemCatalogue ended = catalogues(Map.of()).perRequest().forRun(EARLIER_RUN, true);

        assertThat(ended.entries()).extracting(CatalogueEntry::name).containsExactly("billing.internal:8080");
    }

    @Test
    void eachEndedRunHasItsOwnCatalogue() {
        storeTraceOfAnEndedRun("t1", "http://billing.internal:8080/invoices");
        store.beginRun(EARLIER_RUN.plusSeconds(60));
        store.addSpan(call("t2", "http://other.internal:9000/x"));
        store.addSpan(root("t2"));
        store.beginRun(THIS_RUN);

        assertThat(catalogues(Map.of()).perRequest().forRun(EARLIER_RUN, true).entries())
                .extracting(CatalogueEntry::name)
                .containsExactly("billing.internal:8080");
    }

    @Test
    void anUnstartedRunsLiveTracesAreNotAnEndedRun() {
        store.beginRun(null);
        store.addSpan(call("t1", "http://billing.internal:8080/invoices"));
        store.addSpan(root("t1"));
        store.beginRun(null);
        store.addSpan(call("t2", "http://other.internal:9000/x"));
        store.addSpan(root("t2"));

        assertThat(catalogues(Map.of()).perRequest().forRun(null, true).entries())
                .extracting(CatalogueEntry::name)
                .containsExactly("billing.internal:8080");
    }

    @Test
    void theCurrentCatalogueMergesDeclaredAndSeen() {
        SystemKey redis = SystemKey.store("redis", "10.0.0.5:6379");
        SystemCatalogues catalogues =
                catalogues(Map.of(redis, SystemDetails.empty().withProduct("Redis")));

        SystemCatalogue current = catalogues.current();

        assertThat(current.entries())
                .extracting(CatalogueEntry::name, CatalogueEntry::declared)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("orders-db", true),
                        org.assertj.core.groups.Tuple.tuple("billing", true),
                        org.assertj.core.groups.Tuple.tuple("Redis", false));
        assertThat(catalogues.perRequest().forRun(THIS_RUN, false).entries()).isEqualTo(current.entries());
        assertThat(catalogues.configurationFor(false).declared()).hasSize(2);
    }

    @Test
    void oneRequestBuildsEachRunsCatalogueOnce() {
        storeTraceOfAnEndedRun("t1", "http://billing.internal:8080/invoices");
        SystemCatalogues request = catalogues(Map.of()).perRequest();

        assertThat(request.forRun(EARLIER_RUN, true)).isSameAs(request.forRun(EARLIER_RUN, true));
        assertThat(request.forRun(null, false)).isSameAs(request.forRun(THIS_RUN, false));
    }

    @Test
    void theRunsCatalogueIsNotKeptBeyondARequest() {
        storeTraceOfAnEndedRun("t1", "http://billing.internal:8080/invoices");
        SystemCatalogues catalogues = catalogues(Map.of());

        assertThat(catalogues.forRun(EARLIER_RUN, true)).isNotSameAs(catalogues.forRun(EARLIER_RUN, true));
    }

    @Test
    void upkeepRootsNameNoSystem() {
        store.beginRun(EARLIER_RUN);
        store.addSpan(Spans.jdbcConnection("pool-upkeep").in("t9").build());
        store.beginRun(THIS_RUN);

        assertThat(catalogues(Map.of()).perRequest().forRun(EARLIER_RUN, true).entries())
                .isEmpty();
    }

    @Test
    void withoutAStoreAnEndedRunHasNoSystems() {
        assertThat(SystemCatalogues.NONE.perRequest().forRun(EARLIER_RUN, true).entries())
                .isEmpty();
        assertThat(SystemCatalogues.NONE.current().entries()).isEmpty();
    }

    /**
     * A span names its cluster by id, and nothing tells which declared cluster has that id. So with several
     * declared, the seen id lists as a system of its own beside them.
     */
    @Test
    void aClusterIdSeenBesideSeveralDeclaredClustersListsOnItsOwn() {
        SystemKey first = SystemKey.kafkaBootstrap("kafka-a:9092");
        SystemKey second = SystemKey.kafkaBootstrap("kafka-b:9092");
        SystemKey seen = SystemKey.kafkaCluster("abc");
        DeclaredSystems declared = new DeclaredSystems(
                () -> List.of(() -> List.of(
                        new DeclaredSystem(
                                first,
                                SystemDetails.empty()
                                        .withProduct("Kafka")
                                        .withBootstrapServers(List.of("kafka-a:9092"))),
                        new DeclaredSystem(
                                second,
                                SystemDetails.empty()
                                        .withProduct("Kafka")
                                        .withBootstrapServers(List.of("kafka-b:9092"))))),
                () -> null,
                List::of,
                List::of,
                () -> 0);
        declared.markReady();
        SystemCatalogues catalogues = new SystemCatalogues(
                declared,
                new SpanSystems(new MaskingEngine()),
                () -> Map.of(seen, SystemDetails.empty().withProduct("Kafka").withClusterId("abc")),
                () -> store);

        assertThat(catalogues.current().entries())
                .extracting(CatalogueEntry::key)
                .containsExactlyInAnyOrder(first, second, seen);
    }
}
