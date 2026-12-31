package org.peekaboot.backend.tracing.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.peekaboot.backend.testsupport.Logs.log;
import static org.peekaboot.backend.testsupport.Spans.asyncTask;
import static org.peekaboot.backend.testsupport.Spans.jdbcDuplicate;
import static org.peekaboot.backend.testsupport.Spans.jdbcQuery;
import static org.peekaboot.backend.testsupport.Spans.span;
import static org.peekaboot.backend.tracing.store.UnstoredBundles.UNFILED;
import static org.peekaboot.backend.tracing.store.UnstoredBundles.bundle;

import io.micrometer.tracing.Span;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.testsupport.Monitors;
import org.peekaboot.backend.testsupport.RequestCompletedEvents;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.AsyncTaskMarker;

class TraceDataBundleTest {

    private static final String SQL = "SELECT * FROM person";
    private static final int NO_CAP = Integer.MAX_VALUE;

    /** The cap can evict an async entry between listing and mapping, and the row then maps as the whole trace. */
    @Test
    void anySpanReadsTheWholeTraceWhereTheSubtreeRootIsNotStored() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        bundle.addSpan(span("root").build(), UNFILED);
        bundle.addSpan(span("other").parent("root").build(), UNFILED);

        assertThat(bundle.anySpan("evicted-entry", (span, entry) -> "other".equals(span.spanId())))
                .isTrue();
        assertThat(bundle.anySpan("root", (span, entry) -> "other".equals(span.spanId())))
                .isTrue();
        assertThat(bundle.anySpan("other", (span, entry) -> "root".equals(span.spanId())))
                .as("a stored subtree root reads only its own subtree")
                .isFalse();
    }

    /** A visit that classifies a span would otherwise hold up every export into this trace. */
    @Test
    void forEachSpanVisitsEverySpanWithTheSpanLockReleased() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        bundle.addSpan(span("root").build(), UNFILED);
        bundle.addSpan(span("other").parent("root").build(), UNFILED);
        List<String> visited = new ArrayList<>();
        List<List<String>> monitorsHeld = new ArrayList<>();

        bundle.forEachSpan(null, (span, entry) -> {
            visited.add(span.spanId());
            monitorsHeld.add(Monitors.heldBy(Thread.currentThread()));
        });

        assertThat(visited).containsExactlyInAnyOrder("root", "other");
        assertThat(monitorsHeld).hasSize(2).allSatisfy(held -> assertThat(held).isEmpty());
    }

    @Test
    void forEachSpanReadsASubtreeAsAnySpanDoes() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        bundle.addSpan(span("root").build(), UNFILED);
        bundle.addSpan(span("child").parent("root").build(), UNFILED);
        bundle.addSpan(span("sibling").parent("root").build(), UNFILED);
        List<String> visited = new ArrayList<>();

        bundle.forEachSpan("child", (span, entry) -> visited.add(span.spanId()));

        assertThat(visited).containsExactly("child");
    }

    @Test
    void spansReturnsSortedSnapshot() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        bundle.addSpan(span("span3").order(3).build(), UNFILED);
        bundle.addSpan(span("span1").order(1).build(), UNFILED);
        bundle.addSpan(span("span2").order(2).build(), UNFILED);

        List<SpanData> spans = bundle.snapshot().spans();

        assertThat(spans).extracting(SpanData::spanId).containsExactly("span1", "span2", "span3");
    }

    /** The flag flips on the first eviction and stays: a trimmed trace never reads as complete again. */
    @Test
    void addSpanTrimsOldestBeyondLimit() {
        TraceDataBundle bundle = bundle("trace1", 3, NO_CAP);
        for (int i = 1; i <= 3; i++) {
            bundle.addSpan(span("span" + i).order(i).build(), UNFILED);
        }
        assertThat(bundle.snapshot().droppedSpans()).isZero();

        bundle.addSpan(span("span4").order(4).build(), UNFILED);
        bundle.addSpan(span("span5").order(5).build(), UNFILED);

        assertThat(bundle.snapshot().spans()).extracting(SpanData::spanId).containsExactly("span3", "span4", "span5");
        assertThat(bundle.snapshot().droppedSpans()).isEqualTo(2);
    }

    @Test
    void anErrorLogAloneFailsTheSnapshot() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        bundle.addSpan(span("root").build(), UNFILED);
        bundle.addLog(log("trace1").inSpan("root").at("ERROR").build(), UNFILED);

        assertThat(bundle.snapshot().failed()).isTrue();
    }

    /** The filing runs inside the span lock: a reader that comes in meanwhile waits for it. */
    @Test
    void aReaderWaitsWhileTheSpanIsFiled() throws InterruptedException {
        TraceDataBundle bundle = bundle("trace1", NO_CAP, NO_CAP);
        CompletableFuture<TraceData> read = new CompletableFuture<>();
        AtomicReference<Thread> reader = new AtomicReference<>();
        List<Boolean> readWhileFiling = new ArrayList<>();

        bundle.addSpan(span("root").build(), filing -> {
            Thread writer = Thread.currentThread();
            reader.set(Thread.ofPlatform().start(() -> read.complete(filing.snapshot())));
            await().until(() -> read.isDone() || Monitors.isWaitingFor(reader.get(), writer));
            readWhileFiling.add(read.isDone());
        });
        assertThat(reader.get().join(Duration.ofSeconds(10)))
                .as("reader finished")
                .isTrue();

        assertThat(readWhileFiling).containsExactly(false);
        assertThat(read.orTimeout(10, TimeUnit.SECONDS).join().complete()).isTrue();
    }

    /** An ERROR line raises the failure flag and files the trace under the lock the snapshot reads the flag under. */
    @Test
    void aReaderWaitsWhileAnErrorLineIsFiled() throws InterruptedException {
        TraceDataBundle bundle = bundle("trace1", NO_CAP, NO_CAP);
        CompletableFuture<TraceData> read = new CompletableFuture<>();
        AtomicReference<Thread> reader = new AtomicReference<>();
        List<Boolean> readWhileFiling = new ArrayList<>();

        bundle.addLog(log("trace1").at("ERROR").build(), filing -> {
            Thread writer = Thread.currentThread();
            reader.set(Thread.ofPlatform().start(() -> read.complete(filing.snapshot())));
            await().until(() -> read.isDone() || Monitors.isWaitingFor(reader.get(), writer));
            readWhileFiling.add(read.isDone());
        });
        assertThat(reader.get().join(Duration.ofSeconds(10)))
                .as("reader finished")
                .isTrue();

        assertThat(readWhileFiling).containsExactly(false);
        assertThat(read.orTimeout(10, TimeUnit.SECONDS).join().failed()).isTrue();
    }

    @Test
    void aLineBelowErrorFilesNothing() {
        TraceDataBundle bundle = bundle("trace1", NO_CAP, NO_CAP);
        List<TraceDataBundle> filed = new ArrayList<>();

        bundle.addLog(log("trace1").at("WARN").build(), filed::add);

        assertThat(filed).isEmpty();
        assertThat(bundle.capturedLogs().logs()).hasSize(1);
    }

    @Test
    void aServerSpanAnswering5xxAloneFailsTheSnapshot() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        bundle.addSpan(
                span("root")
                        .kind(Span.Kind.SERVER)
                        .tag("http.response.status_code", "502")
                        .build(),
                UNFILED);

        assertThat(bundle.snapshot().failed()).isTrue();
    }

    @Test
    void aPlainSpanLeavesTheSnapshotUnfailed() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        bundle.addSpan(span("root").kind(Span.Kind.SERVER).build(), UNFILED);

        assertThat(bundle.snapshot().failed()).isFalse();
    }

    @Test
    void collapsesADuplicateChildArrivingBeforeItsRealParent() {
        // The expected OTel BatchSpanProcessor export ordering: a duplicate span is a
        // direct child of the real span it duplicates, and a span cannot end (and so
        // export) before the ancestor containing it does - so the duplicate normally
        // arrives here first, before the real span it needs to be compared against.
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        SpanData duplicate = jdbcDuplicate("dup1", "parent1", SQL).order(1).build();
        SpanData real = jdbcQuery("parent1", SQL).order(2).build();

        bundle.addSpan(duplicate, UNFILED);
        bundle.addSpan(real, UNFILED);

        assertThat(bundle.snapshot().spans()).extracting(SpanData::spanId).containsExactly("parent1");
    }

    @Test
    void collapsesADuplicateWhoseRealParentIsAlreadyStored() {
        // The uncommon ordering - covered for robustness, not because it's expected in
        // production, since a faithful fold must not assume the child-before-parent
        // ordering is the only one it will ever see.
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        SpanData real = jdbcQuery("parent1", SQL).order(1).build();
        SpanData duplicate = jdbcDuplicate("dup1", "parent1", SQL).order(2).build();

        bundle.addSpan(real, UNFILED);
        bundle.addSpan(duplicate, UNFILED);

        assertThat(bundle.snapshot().spans()).extracting(SpanData::spanId).containsExactly("parent1");
    }

    @Test
    void reparentsAGrandchildThatArrivedBeforeItsDuplicateAncestorWasFolded() {
        // Nesting depth means the grandchild ends (and so exports) before the duplicate
        // that contains it, which in turn ends before the real span - so all three arrive
        // in the reverse of their logical parent-child order.
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        SpanData grandchild =
                jdbcDuplicate("rs1", "dup1", SQL).named("result-set").order(1).build();
        SpanData duplicate = jdbcDuplicate("dup1", "parent1", SQL).order(2).build();
        SpanData real = jdbcQuery("parent1", SQL).order(3).build();

        bundle.addSpan(grandchild, UNFILED);
        bundle.addSpan(duplicate, UNFILED);
        bundle.addSpan(real, UNFILED);

        List<SpanData> spans = bundle.snapshot().spans();
        assertThat(spans).extracting(SpanData::spanId).containsExactly("rs1", "parent1");
        assertThat(spans.stream()
                        .filter(s -> "rs1".equals(s.spanId()))
                        .findFirst()
                        .orElseThrow()
                        .parentId())
                .as("the grandchild must resolve to the surviving real span, not the folded-away duplicate")
                .isEqualTo("parent1");
    }

    @Test
    void resolveSpanIdFollowsTheRedirectChainToTheSurvivingSpan() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        SpanData duplicate = jdbcDuplicate("dup1", "parent1", SQL).order(1).build();
        SpanData real = jdbcQuery("parent1", SQL).order(2).build();

        bundle.addSpan(duplicate, UNFILED);
        bundle.addSpan(real, UNFILED);

        assertThat(bundle.resolveSpanId("dup1")).isEqualTo("parent1");
        assertThat(bundle.resolveSpanId("unrelated")).isEqualTo("unrelated");
        assertThat(bundle.resolveSpanId(null)).isNull();
    }

    @Test
    void doesNotCollapseAChildWithDifferentTagsFromItsParent() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        SpanData parent = jdbcQuery("parent1", "SELECT * FROM person").order(1).build();
        SpanData child = jdbcQuery("child1", "SELECT * FROM orders")
                .parent("parent1")
                .order(2)
                .build();

        bundle.addSpan(parent, UNFILED);
        bundle.addSpan(child, UNFILED);

        assertThat(bundle.snapshot().spans()).extracting(SpanData::spanId).containsExactly("parent1", "child1");
    }

    /** Folded away it would cost the trace its error flag where the parent is stored first, and its exception where the duplicate is. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFailingDuplicateOfAParentThatSucceededKeepsItsErrorAndDetail(boolean duplicateArrivesFirst) {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        SpanData real = jdbcQuery("real", SQL).order(1).build();
        SpanData duplicate = jdbcDuplicate("dup", "real", SQL)
                .exception("java.sql.SQLException", "boom")
                .order(2)
                .build();

        for (SpanData span : duplicateArrivesFirst ? List.of(duplicate, real) : List.of(real, duplicate)) {
            bundle.addSpan(span, UNFILED);
        }

        TraceData snapshot = bundle.snapshot();
        assertThat(snapshot.failed()).isTrue();
        assertThat(snapshot.spans()).extracting(SpanData::spanId).containsExactly("real", "dup");
        assertThat(snapshot.spans().getLast().exception().message()).isEqualTo("boom");
    }

    /** A method that calls itself under {@code @Observed} nests two spans alike in name and tags; neither is a datasource span. */
    @Test
    void aRecursiveCallKeepsBothSpans() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        SpanData inner = span("inner")
                .parent("outer")
                .named("OrderService.process")
                .order(2)
                .build();
        SpanData outer = span("outer").named("OrderService.process").order(1).build();

        bundle.addSpan(inner, UNFILED);
        bundle.addSpan(outer, UNFILED);

        assertThat(bundle.snapshot().spans()).extracting(SpanData::spanId).containsExactly("outer", "inner");
    }

    @Test
    void theCapCountsRealSpansNotDuplicateArtifacts() {
        // Five real spans, each followed by its double-instrumented duplicate arriving
        // first (as in production) - ten raw addSpan calls against a cap of five. If the
        // cap counted raw arrivals rather than folded spans, this trace would truncate.
        TraceDataBundle bundle = bundle("trace1", 5, NO_CAP);
        for (int i = 0; i < 5; i++) {
            String realId = "real" + i;
            long duplicateOrder = 2L * i + 1;
            bundle.addSpan(
                    jdbcDuplicate("dup" + i, realId, "SELECT " + i)
                            .order(duplicateOrder)
                            .build(),
                    UNFILED);
            bundle.addSpan(
                    jdbcQuery(realId, "SELECT " + i).order(duplicateOrder + 1).build(), UNFILED);
        }

        assertThat(bundle.snapshot().spans())
                .as("ten raw arrivals must not truncate a trace with only five real spans")
                .hasSize(5);
        assertThat(bundle.snapshot().droppedSpans())
                .as("ten raw arrivals must not truncate a trace with only five real spans")
                .isZero();
    }

    @Test
    void pairsFoldedBeyondTheCapCountOneDroppedSpanEach() {
        // 500 real+duplicate pairs against a cap of 10: every pair folds to one span before
        // the cap is checked, so each eviction drops one real span and no duplicate.
        int cap = 10;
        TraceDataBundle bundle = bundle("trace1", cap, NO_CAP);
        int pairs = 500;
        for (int i = 0; i < pairs; i++) {
            String realId = "real" + i;
            long duplicateOrder = 2L * i + 1;
            bundle.addSpan(
                    jdbcDuplicate("dup" + i, realId, "SELECT " + i)
                            .order(duplicateOrder)
                            .build(),
                    UNFILED);
            bundle.addSpan(
                    jdbcQuery(realId, "SELECT " + i).order(duplicateOrder + 1).build(), UNFILED);
        }

        assertThat(bundle.snapshot().spans()).hasSize(cap);
        assertThat(bundle.snapshot().droppedSpans()).isEqualTo(pairs - cap);
    }

    @Test
    void chainedFoldsBeyondTheCapCountOneDroppedSpanEach() {
        // Triple instrumentation (three spans that pairwise match, nested three deep) does
        // not occur in production, but the fold must stay correct if it ever did: gc folds
        // into dup1, dup1 into the survivor, and the three count as one span against the cap.
        int cap = 10;
        TraceDataBundle bundle = bundle("trace1", cap, NO_CAP);
        int triples = 500;
        for (int i = 0; i < triples; i++) {
            long innermostOrder = 3L * i + 1;
            String survivorId = "survivor" + i;
            String dup1Id = "dup1-" + i;
            String gcId = "gc-" + i;
            // arrival order: innermost duplicate first, then the mid duplicate, then the
            // real span - the expected child-before-parent export ordering, three deep
            bundle.addSpan(
                    jdbcQuery(gcId, "SELECT " + i)
                            .parent(dup1Id)
                            .tag("peer.service", "ds-inner")
                            .order(innermostOrder)
                            .build(),
                    UNFILED);
            bundle.addSpan(
                    jdbcQuery(dup1Id, "SELECT " + i)
                            .parent(survivorId)
                            .tag("peer.service", "ds-mid")
                            .order(innermostOrder + 1)
                            .build(),
                    UNFILED);
            bundle.addSpan(
                    jdbcQuery(survivorId, "SELECT " + i)
                            .order(innermostOrder + 2)
                            .build(),
                    UNFILED);
        }

        assertThat(bundle.snapshot().spans()).hasSize(cap);
        assertThat(bundle.snapshot().droppedSpans()).isEqualTo(triples - cap);
    }

    @Test
    void spansCanBeReadWhileSpansAreAdded() throws Exception {
        // The OTel batch exporter adds spans on its own thread while the
        // toolbar polls the API; reading must not throw
        // ConcurrentModificationException or return a corrupt snapshot.
        TraceDataBundle bundle = bundle("trace1", NO_CAP, NO_CAP);
        int totalSpans = 20_000;

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> writer = executor.submit(() -> {
                for (int i = 0; i < totalSpans; i++) {
                    bundle.addSpan(span("span" + i).order(i).build(), UNFILED);
                }
            });

            // reads race the writer on purpose
            while (!writer.isDone()) {
                List<SpanData> snapshot = bundle.snapshot().spans();
                assertThat(snapshot).isSortedAccordingTo(Comparator.comparingLong(SpanData::creationOrder));
            }
            writer.get();
        } finally {
            executor.shutdownNow();
        }

        assertThat(bundle.snapshot().spans()).hasSize(totalSpans);
    }

    /** Children export before their parents, so until a span without a parent arrives the stored spans are pieces of a request still running. */
    @Test
    void aTraceIsInFlightUntilASpanWithoutAParentArrives() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(
                span("query").named("SELECT person").parent("handler").order(1).build(), UNFILED);
        bundle.addSpan(
                span("handler")
                        .named("PersonController.list")
                        .parent("root")
                        .order(2)
                        .build(),
                UNFILED);

        TraceData inFlight = bundle.snapshot();
        assertThat(inFlight.rootSpan()).isNull();
        assertThat(inFlight.complete()).isFalse();
        assertThat(bundle.listingRoots().fragment()).isTrue();

        bundle.addSpan(span("root").named("GET /persons").order(3).build(), UNFILED);

        TraceData complete = bundle.snapshot();
        assertThat(complete.rootSpan().spanId()).isEqualTo("root");
        assertThat(complete.complete()).isTrue();
        assertThat(bundle.listingRoots().fragment()).isFalse();
    }

    /** An inbound request continuing a caller's trace has a parent that is never exported here; it is this trace's root. */
    @Test
    void aSpanContinuingACallersTraceIsItsRoot() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(
                span("query").named("SELECT person").parent("inbound").order(1).build(), UNFILED);
        bundle.addSpan(
                span("inbound")
                        .named("GET /persons")
                        .kind(Span.Kind.SERVER)
                        .remoteParent("caller-in-another-service")
                        .order(2)
                        .build(),
                UNFILED);

        TraceData snapshot = bundle.snapshot();
        assertThat(snapshot.rootSpan().spanId()).isEqualTo("inbound");
        assertThat(snapshot.complete()).isTrue();
    }

    /**
     * An application calling itself: the inner request's span has a remote parent that is this
     * application's own client span. It roots the trace only until that span arrives, and the
     * real root outranks it.
     */
    @Test
    void aSpanWithoutAParentOutranksOneContinuingARemoteCaller() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(
                span("inner")
                        .named("GET /api/person/{id}")
                        .kind(Span.Kind.SERVER)
                        .remoteParent("client")
                        .order(1)
                        .build(),
                UNFILED);
        assertThat(bundle.snapshot().rootSpan().spanId()).isEqualTo("inner");

        bundle.addSpan(
                span("client")
                        .named("http get")
                        .kind(Span.Kind.CLIENT)
                        .parent("handler")
                        .order(2)
                        .build(),
                UNFILED);
        TraceData clientArrived = bundle.snapshot();
        assertThat(clientArrived.rootSpan()).isNull();
        assertThat(clientArrived.complete()).isFalse();

        bundle.addSpan(
                span("handler")
                        .named("OrderController.orders")
                        .parent("root")
                        .order(3)
                        .build(),
                UNFILED);
        bundle.addSpan(
                span("root")
                        .named("GET /orders")
                        .kind(Span.Kind.SERVER)
                        .order(4)
                        .build(),
                UNFILED);
        assertThat(bundle.snapshot().rootSpan().spanId()).isEqualTo("root");
    }

    /** Late async work can push the root out past the span cap; the request still ended. */
    @Test
    void aTraceStaysCompleteAfterTheCapEvictsItsRoot() {
        TraceDataBundle bundle = bundle("trace1", 2, NO_CAP);
        bundle.addSpan(
                span("child").named("SELECT person").parent("root").order(1).build(), UNFILED);
        bundle.addSpan(span("root").named("GET /persons").order(2).build(), UNFILED);
        bundle.addSpan(
                span("late-1").named("late work one").parent("root").order(3).build(), UNFILED);
        bundle.addSpan(
                span("late-2").named("late work two").parent("root").order(4).build(), UNFILED);

        TraceData snapshot = bundle.snapshot();
        assertThat(snapshot.spans()).extracting(SpanData::spanId).containsExactly("late-1", "late-2");
        assertThat(snapshot.rootSpan()).isNull();
        assertThat(snapshot.complete()).isTrue();
        assertThat(bundle.listingRoots().fragment()).isFalse();
    }

    /** An orphaned task is no root. It stays an entry, so the listing shows it as a row of its own. */
    @Test
    void anOrphanedTaskIsAnEntryOfAnInFlightTrace() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(asyncSpan("async", "root", 40, 1_000), UNFILED);

        ListingRoots orphaned = bundle.listingRoots();
        assertThat(orphaned.root()).isNull();
        assertThat(orphaned.fragment()).isTrue();
        assertThat(orphaned.asyncEntries()).extracting(SpanData::spanId).containsExactly("async");

        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);

        ListingRoots enclosed = bundle.listingRoots();
        assertThat(enclosed.root().spanId()).isEqualTo("root");
        assertThat(enclosed.fragment()).isFalse();
        assertThat(enclosed.asyncEntries()).extracting(SpanData::spanId).containsExactly("async");
    }

    @Test
    void anEmptyBundleIsNeitherCompleteNorAFragment() {
        TraceDataBundle bundle = bundle("trace1", NO_CAP, NO_CAP);

        assertThat(bundle.snapshot().complete()).isFalse();
        assertThat(bundle.listingRoots().fragment()).isFalse();
    }

    /** The listing filters read one trace's facts in one go, so they see one moment. */
    @Test
    void listingRootsCarryTheFactsTheListingFiltersRead() {
        TraceDataBundle bundle = bundle("trace1", NO_CAP, NO_CAP);
        bundle.addSpan(span("child").parent("root").at(10, 30).build(), UNFILED);
        ListingRoots inFlight = bundle.listingRoots();
        bundle.addSpan(
                span("root")
                        .at(0, 100)
                        .exception("java.lang.IllegalStateException", "boom")
                        .build(),
                UNFILED);
        ListingRoots done = bundle.listingRoots();

        assertThat(inFlight.complete()).isFalse();
        assertThat(inFlight.failed()).isFalse();
        assertThat(inFlight.startTime()).isEqualTo(Instant.EPOCH.plusMillis(10));
        assertThat(inFlight.durationMs()).isEqualTo(30);
        assertThat(done.complete()).isTrue();
        assertThat(done.failed()).isTrue();
        assertThat(done.startTime()).isEqualTo(Instant.EPOCH);
        assertThat(done.durationMs()).isEqualTo(100);
    }

    /** The error digest asks on every input that can complete or fail a trace, in either arrival order. */
    @Test
    void aBundleIsCompleteAndFailedOnceItsRootAndAFailureAreStored() {
        TraceDataBundle failedFirst = bundle("trace1", NO_CAP, NO_CAP);
        failedFirst.addSpan(failedChild(), UNFILED);
        TraceDataBundle rootFirst = bundle("trace2", NO_CAP, NO_CAP);
        rootFirst.addSpan(span("root").build(), UNFILED);

        assertThat(failedFirst.completeAndFailed()).as("a failed child alone").isFalse();
        assertThat(rootFirst.completeAndFailed())
                .as("a root that did not fail alone")
                .isFalse();

        failedFirst.addSpan(span("root").build(), UNFILED);
        rootFirst.addSpan(failedChild(), UNFILED);

        assertThat(failedFirst.completeAndFailed())
                .as("the root after the failure")
                .isTrue();
        assertThat(rootFirst.completeAndFailed())
                .as("the failure after the root")
                .isTrue();
    }

    @Test
    void aBundleWithoutAsyncSpansListsNoAsyncEntries() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);

        assertThat(bundle.listingRoots().asyncEntries()).isEmpty();
    }

    /**
     * The Slow bucket admits a trace by the window its spans have covered, and the listed
     * duration must be that same number: a truncated trace whose earliest spans were evicted
     * must not display a duration below the threshold it was admitted at.
     */
    @Test
    void snapshotReportsTheWindowTheSlowBucketAdmittedEvenAfterEviction() {
        TraceDataBundle bundle = bundle("trace1", 2, NO_CAP);
        bundle.addSpan(span("span1").at(100, 50).order(1).build(), UNFILED);
        bundle.addSpan(span("span2").at(200, 50).order(2).build(), UNFILED);
        bundle.addSpan(span("span3").at(300, 50).order(3).build(), UNFILED);

        TraceData snapshot = bundle.snapshot();

        assertThat(snapshot.spans()).extracting(SpanData::spanId).containsExactly("span2", "span3");
        assertThat(snapshot.startTime()).isEqualTo(Instant.EPOCH.plusMillis(100));
        assertThat(snapshot.duration()).isEqualTo(Duration.ofMillis(250));
        assertThat(snapshot.droppedSpans()).isPositive();
    }

    @Test
    void snapshotReportsTheSynchronousWindowAsTheDuration() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 40, 240_000), UNFILED);

        TraceData snapshot = bundle.snapshot();

        assertThat(snapshot.duration()).isEqualTo(Duration.ofMillis(50));
    }

    @Test
    void snapshotCarriesTheRootSpanTheBundleChose() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(span("child").parent("parent").order(1).build(), UNFILED);
        bundle.addSpan(span("parent").order(2).build(), UNFILED);

        TraceData snapshot = bundle.snapshot();

        assertThat(snapshot.traceId()).isEqualTo("trace1");
        assertThat(snapshot.rootSpan().spanId()).isEqualTo("parent");
        assertThat(snapshot.droppedSpans()).isZero();
    }

    /**
     * A cycle has no span without a parent, so it reads as in flight;
     * {@code TraceTreeMapperShapeTest.aTraceThatIsOnlyACycleStillShowsEverySpan} shows the mapper
     * still serves every span. It does not occur in production, but the rule must hold for every
     * shape the fold can leave.
     */
    @Test
    void aTraceThatIsOnlyACycleHasNoRoot() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        bundle.addSpan(jdbcQuery("a", "SELECT 1").parent("dup").order(1).build(), UNFILED);
        bundle.addSpan(jdbcQuery("b", "SELECT 2").parent("a").order(2).build(), UNFILED);
        bundle.addSpan(jdbcDuplicate("dup", "b", "SELECT 2").order(3).build(), UNFILED);

        TraceData snapshot = bundle.snapshot();

        assertThat(snapshot.rootSpan()).isNull();
        assertThat(snapshot.complete()).isFalse();
    }

    /** Such a span would fold into itself and its redirect would never resolve; taken, it hangs, hence the timeout. */
    @Test
    void aSpanNamingItselfAsItsParentIsRefused() {
        TraceDataBundle bundle = bundle("trace1", 100, NO_CAP);
        SpanData selfParented = jdbcQuery("s1", SQL).parent("s1").build();

        assertTimeoutPreemptively(
                Duration.ofSeconds(5),
                () -> assertThatIllegalArgumentException()
                        .isThrownBy(() -> bundle.addSpan(selfParented, UNFILED))
                        .withMessage("span s1 names itself as its parent"));
        assertThat(bundle.snapshot().spans()).isEmpty();
    }

    @Test
    void snapshotOfAnEmptyBundleHasNoRootAndNoWindow() {
        TraceData snapshot = bundle("trace1", NO_CAP, NO_CAP).snapshot();

        assertThat(snapshot.spans()).isEmpty();
        assertThat(snapshot.rootSpan()).isNull();
        assertThat(snapshot.startTime()).isNull();
        assertThat(snapshot.duration()).isNull();
    }

    @Test
    void theSynchronousWindowMatchesTheSpanWindowWithoutAsyncSpans() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);
        bundle.addSpan(plainSpan("child", "root", 10, 20), UNFILED);

        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
        assertThat(bundle.snapshot().asyncSpanIds()).isEmpty();
    }

    /**
     * The point of the feature: background work a caller never waited for must not lengthen
     * the work that triggered it.
     */
    @Test
    void theSynchronousWindowExcludesAnAsyncSubtree() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 40, 240_000), UNFILED);

        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
    }

    /**
     * Spans are stored child-before-parent, so a descendant of an async span counts as
     * synchronous until its marked parent arrives and takes it into the subtree.
     */
    @Test
    void anAsyncSubtreesDescendantsAreExcludedEvenWhenTheyArriveFirst() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("deep", "async", 100, 239_000), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 40, 240_000), UNFILED);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);

        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
    }

    @Test
    void theSynchronousWindowFallsBackToTheSpanWindowForAPurelyAsyncBundle() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(asyncSpan("async", "gone", 0, 3_700), UNFILED);

        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(3_700));
    }

    @Test
    void asyncEntriesNameTheSubtreeRootAndNotItsDescendants() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 40, 1_000), UNFILED);
        bundle.addSpan(plainSpan("deep", "async", 50, 900), UNFILED);

        assertThat(bundle.listingRoots().asyncEntries())
                .extracting(SpanData::spanId)
                .containsExactly("async");
        assertThat(bundle.snapshot().asyncSpanIds()).containsExactlyInAnyOrder("async", "deep");
    }

    /**
     * Async work dispatched from inside async work is genuinely nested, so the inner span is
     * part of the outer subtree rather than an entry of its own.
     */
    @Test
    void nestedAsyncWorkYieldsOnlyTheOuterEntry() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);
        bundle.addSpan(asyncSpan("outer", "root", 40, 2_000), UNFILED);
        bundle.addSpan(asyncSpan("inner", "outer", 100, 1_000), UNFILED);

        assertThat(bundle.listingRoots().asyncEntries())
                .extracting(SpanData::spanId)
                .containsExactly("outer");
    }

    /**
     * TraceData.duration is the number the Slow bucket admitted the trace by, and eviction
     * must not lower it - the same invariant
     * snapshotReportsTheWindowTheSlowBucketAdmittedEvenAfterEviction pins for the full window.
     */
    @Test
    void theSynchronousWindowSurvivesSpanEviction() {
        TraceDataBundle bundle = bundle("trace1", 2, NO_CAP);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 40, 1_000), UNFILED);
        bundle.addSpan(plainSpan("later", "root", 20, 10), UNFILED);

        assertThat(bundle.snapshot().droppedSpans()).isPositive();
        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
    }

    /**
     * A late async entry makes the bundle recompute the synchronous window, and the spans the
     * cap already evicted must still count: they are what the caller waited for, and the window
     * is the number the Slow bucket admitted the trace by.
     */
    @Test
    void aLateAsyncEntryKeepsTheSynchronousTimeOfEvictedSpans() {
        TraceDataBundle bundle = bundle("trace1", 3, NO_CAP);
        bundle.addSpan(plainSpan("slow", "root", 0, 1_500), UNFILED);
        bundle.addSpan(plainSpan("quick", "root", 10, 10), UNFILED);
        bundle.addSpan(plainSpan("background", "async", 100, 2_900), UNFILED);
        // evicts "slow"
        bundle.addSpan(plainSpan("later", "root", 30, 10), UNFILED);
        // evicts "quick", and moves "background" out of the synchronous window
        bundle.addSpan(asyncSpan("async", "root", 90, 3_010), UNFILED);

        assertThat(bundle.snapshot().droppedSpans()).isPositive();
        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(1_500));
    }

    /**
     * Eviction must not open a gap between the two windows where the async work adds no time of
     * its own. The late entry refolds the synchronous window after "first" was evicted, and that
     * refold has to start from the evicted span.
     */
    @Test
    void asyncWorkInsideTheSynchronousWindowKeepsBothWindowsEqualUnderEviction() {
        TraceDataBundle bundle = bundle("trace1", 3, NO_CAP);
        bundle.addSpan(plainSpan("first", "root", 0, 1_500), UNFILED);
        // shares the window's start, so its joining the subtree forces a refold
        bundle.addSpan(plainSpan("background", "async", 0, 800), UNFILED);
        bundle.addSpan(plainSpan("quick", "root", 10, 10), UNFILED);
        // evicts "first"
        bundle.addSpan(plainSpan("later", "root", 30, 10), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 0, 900), UNFILED);

        assertThat(bundle.snapshot().droppedSpans()).isPositive();
        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(1_500));
    }

    /**
     * A span's stated parentId can point at a JDBC span already folded away as a duplicate by
     * the time async membership is computed, so ancestry must go through
     * {@code TraceDataBundle#resolve} rather than the raw id: skipping it loses membership for
     * any subtree hanging off a deduplicated span, and deduplicated JDBC spans are exactly what
     * an enrichment task produces.
     */
    @Test
    void asyncMembershipFollowsResolveThroughAFoldedAwayDuplicateAncestor() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        SpanData leaf = plainSpan("leaf", "dup", 100_000, 5_000);
        SpanData duplicate =
                jdbcDuplicate("dup", "real", "SELECT 1").at(150, 100).build();
        SpanData real =
                jdbcQuery("real", "SELECT 1").parent("async").at(100, 50).build();
        SpanData async = asyncSpan("async", "root", 40, 10_000);
        SpanData root = plainSpan("root", null, 0, 50);

        // child-before-parent, the real export order: leaf, then its stated parent (the
        // duplicate), then the real span the duplicate folds into, then async, then root
        bundle.addSpan(leaf, UNFILED);
        bundle.addSpan(duplicate, UNFILED);
        bundle.addSpan(real, UNFILED);
        bundle.addSpan(async, UNFILED);
        bundle.addSpan(root, UNFILED);

        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
    }

    /**
     * The walk has to go below the entry's direct children. Storing leaf before mid, the real
     * export order, leaves a descendant two hops down that a one-level walk would miss.
     */
    @Test
    void aTwoHopDescendantStoredBeforeItsEntryLeavesTheSynchronousWindow() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        SpanData leaf = plainSpan("leaf", "mid", 20, 40_000);
        SpanData mid = plainSpan("mid", "async", 10, 50_000);
        SpanData async = asyncSpan("async", "root", 5, 100_000);
        SpanData root = plainSpan("root", null, 0, 20);

        bundle.addSpan(leaf, UNFILED);
        bundle.addSpan(mid, UNFILED);
        bundle.addSpan(async, UNFILED);
        bundle.addSpan(root, UNFILED);

        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(20));
    }

    /**
     * A span that outlives its async parent arrives after it and joins through its parent, but
     * its own children arrived before it and have been counting as synchronous.
     */
    @Test
    void aSpanJoiningThroughItsParentTakesItsStoredDescendantsAlong() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("leaf", "late", 100, 9_000), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 40, 1_000), UNFILED);
        bundle.addSpan(plainSpan("late", "async", 50, 9_500), UNFILED);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);

        assertThat(bundle.snapshot().asyncSpanIds()).containsExactlyInAnyOrder("async", "late", "leaf");
        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
    }

    /**
     * The duplicate arrives after the real span it folds into, which is already async. Its
     * children were stored under the duplicate's id and now hang under the real span.
     */
    @Test
    void aDuplicateFoldedIntoAnAsyncSpanBringsItsStoredChildrenAlong() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(plainSpan("leaf", "dup", 100_000, 5_000), UNFILED);
        bundle.addSpan(jdbcQuery("real", "SELECT 1").parent("async").at(100, 50).build(), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 40, 10_000), UNFILED);
        bundle.addSpan(jdbcDuplicate("dup", "real", "SELECT 1").at(110, 30).build(), UNFILED);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);

        assertThat(bundle.snapshot().spans()).extracting(SpanData::spanId).doesNotContain("dup");
        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
    }

    /**
     * The duplicate arrives first and counts as synchronous until the real span absorbs it. That
     * real span enters a subtree as it arrives, so the duplicate's time has to leave the window.
     */
    @Test
    void aDuplicateAbsorbedByAnAsyncSurvivorLeavesTheSynchronousWindow() {
        TraceDataBundle bundle = bundle("trace1", 500, NO_CAP);
        bundle.addSpan(jdbcDuplicate("dup", "real", "SELECT 1").at(110, 5_000).build(), UNFILED);
        bundle.addSpan(asyncSpan("async", "root", 40, 10_000), UNFILED);
        bundle.addSpan(
                jdbcQuery("real", "SELECT 1").parent("async").at(100, 6_000).build(), UNFILED);
        bundle.addSpan(plainSpan("root", null, 0, 50), UNFILED);

        assertThat(bundle.snapshot().spans()).extracting(SpanData::spanId).doesNotContain("dup");
        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
    }

    /**
     * A member stays one after the entry above it is evicted: its time must not fold back into
     * the synchronous window when the next async entry arrives.
     */
    @Test
    void descendantsStoredBeforeTheirEntryIsEvictedStayOutOfTheSynchronousWindow() {
        TraceDataBundle bundle = bundle("trace1", 3, NO_CAP);
        bundle.addSpan(asyncSpan("first", "root", 90, 1_000), UNFILED);
        bundle.addSpan(plainSpan("late", "first", 100, 9_000), UNFILED);
        bundle.addSpan(plainSpan("x", "root", 0, 50), UNFILED);
        // evicts "first"
        bundle.addSpan(plainSpan("y", "root", 10, 10), UNFILED);
        // evicts "late"
        bundle.addSpan(asyncSpan("second", "root", 30, 10), UNFILED);

        assertThat(bundle.snapshot().droppedSpans()).isPositive();
        assertThat(bundle.synchronousWindow()).isEqualTo(Duration.ofMillis(50));
    }

    @Test
    void aFoldedAwayAsyncDuplicateLeavesNoMemberBehind() {
        TraceDataBundle bundle = bundle("trace1", 2, NO_CAP);
        bundle.addSpan(markedTwin("dup", "real"), UNFILED);
        bundle.addSpan(markedTwin("real", "root"), UNFILED);
        bundle.addSpan(plainSpan("x", "root", 0, 50), UNFILED);
        // evicts "real", the last async span stored
        bundle.addSpan(plainSpan("y", "root", 10, 10), UNFILED);

        assertThat(bundle.listingRoots().asyncEntries()).isEmpty();
        assertThat(bundle.snapshot().asyncSpanIds()).isEmpty();
    }

    @Test
    void addLogTrimsOldestBeyondLimit() {
        TraceDataBundle bundle = bundle("trace1", NO_CAP, 3);
        for (int i = 1; i <= 5; i++) {
            bundle.addLog(log("trace1").saying("log" + i).build(), UNFILED);
        }

        assertThat(bundle.capturedLogs().logs())
                .extracting(LogCapturedEvent::message)
                .containsExactly("log3", "log4", "log5");
    }

    /** Every log the cap trims is counted, so a reader can tell a quiet request from a trimmed one. */
    @Test
    void countsTheLogsTheCapDropped() {
        TraceDataBundle bundle = bundle("trace1", NO_CAP, 3);
        for (int i = 1; i <= 5; i++) {
            bundle.addLog(log("trace1").saying("log" + i).build(), UNFILED);
        }

        CapturedLogs captured = bundle.capturedLogs();

        assertThat(captured.logs()).extracting(LogCapturedEvent::message).containsExactly("log3", "log4", "log5");
        assertThat(captured.droppedLogs()).isEqualTo(2);
    }

    /** {@code S} is the skipped server span of an excluded request: never stored, and what the request stored hangs from it. */
    @Test
    void whatAnExcludedRequestStoredLiesUnderItsServerSpan() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(plainSpan("grandchild", "child", 0, 1), UNFILED);
        bundle.addSpan(plainSpan("child", "S", 0, 2), UNFILED);
        bundle.addLog(log("trace1").inSpan("child").build(), UNFILED);
        bundle.addLog(log("trace1").inSpan("S").build(), UNFILED);

        assertThat(bundle.liesUnder("S")).isTrue();
    }

    /** A span and a log that name a folded-away duplicate hang from the span it folded into. */
    @Test
    void whatHangsFromAFoldedDuplicateLiesUnderTheSpanItsSurvivorHangsFrom() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(plainSpan("leaf", "dup", 0, 1), UNFILED);
        bundle.addSpan(jdbcDuplicate("dup", "real", SQL).build(), UNFILED);
        bundle.addSpan(jdbcQuery("real", SQL).parent("S").build(), UNFILED);
        bundle.addLog(log("trace1").inSpan("dup").build(), UNFILED);

        assertThat(bundle.liesUnder("S")).isTrue();
    }

    @Test
    void aSpanOfAnotherRequestDoesNotLieUnderIt() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(plainSpan("child", "S", 0, 1), UNFILED);
        bundle.addSpan(plainSpan("outer-query", "outer", 0, 1), UNFILED);

        assertThat(bundle.liesUnder("S")).isFalse();
    }

    /** A log is captured as it is written, so the calling request's line is there before any of its spans. */
    @Test
    void aLogOfAnotherRequestDoesNotLieUnderIt() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(plainSpan("child", "S", 0, 1), UNFILED);
        bundle.addLog(log("trace1").inSpan("outer-handler").build(), UNFILED);

        assertThat(bundle.liesUnder("S")).isFalse();
    }

    /** An excluded request is never captured, so a stored request is another's. */
    @Test
    void aStoredRequestDoesNotLieUnderIt() {
        TraceDataBundle bundle = bundle("trace1", 10, NO_CAP);
        bundle.addSpan(plainSpan("child", "S", 0, 1), UNFILED);
        bundle.setRequest(RequestCompletedEvents.minimal("trace1"));

        assertThat(bundle.liesUnder("S")).isFalse();
    }

    private static SpanData failedChild() {
        return span("child")
                .parent("root")
                .exception("java.lang.IllegalStateException", "boom")
                .build();
    }

    /**
     * A span carrying Peekaboot's async marker - what AsyncTaskDecorator's observation exports
     * as - with its own span id as the thread tag.
     */
    private SpanData asyncSpan(String spanId, String parentId, long startOffsetMs, long durationMs) {
        return asyncTask(spanId)
                .parent(parentId)
                .tag(AsyncTaskMarker.THREAD_TAG_KEY, spanId)
                .at(startOffsetMs, durationMs)
                .build();
    }

    /**
     * An async span that is a datasource span too, with no thread tag, so two of them are
     * tag-for-tag identical and one folds into the other.
     */
    private SpanData markedTwin(String spanId, String parentId) {
        return asyncTask(spanId)
                .parent(parentId)
                .tag("db.system", "postgresql")
                .at(0, 100)
                .build();
    }

    /** A span named after its own span id. */
    private SpanData plainSpan(String spanId, String parentId, long startOffsetMs, long durationMs) {
        return span(spanId)
                .parent(parentId)
                .named(spanId)
                .at(startOffsetMs, durationMs)
                .build();
    }
}
