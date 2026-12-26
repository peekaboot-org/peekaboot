package org.peekaboot.backend.tracing.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.peekaboot.backend.testsupport.Logs.log;
import static org.peekaboot.backend.testsupport.Logs.untraced;
import static org.peekaboot.backend.testsupport.Spans.asyncTask;
import static org.peekaboot.backend.testsupport.Spans.jdbcDuplicate;
import static org.peekaboot.backend.testsupport.Spans.jdbcQuery;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.backend.testsupport.Latches;
import org.peekaboot.backend.testsupport.Monitors;
import org.peekaboot.backend.testsupport.RequestCompletedEvents;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;
import org.peekaboot.backend.tracing.event.SpanData;

class InMemoryTraceStoreTest {

    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant EARLIER_RUN = Instant.parse("2026-10-30T08:00:00Z");
    private static final Instant LIVE_RUN = Instant.parse("2026-10-31T08:00:00Z");

    private InMemoryTraceStore storage;

    @BeforeEach
    void setUp() {
        storage = TraceStores.withDefaults();
    }

    /** Two stores, as two runs of one application are, number under two numberings. */
    @Test
    void eachStoreNumbersUnderANumberingOfItsOwn() {
        InMemoryTraceStore restarted = TraceStores.withDefaults();

        assertThat(storage.numbering()).isPositive().isNotEqualTo(restarted.numbering());
    }

    @Test
    void anAddedSpanIsStored() {
        storage.addSpan(spanIn("trace1", "span1"));

        var bundle = storage.getTrace("trace1").orElseThrow();
        assertThat(bundle.snapshot().spans()).hasSize(1);
        assertThat(bundle.snapshot().spans().getFirst().spanId()).isEqualTo("span1");
    }

    @Test
    void anAddedLogIsStored() {
        storage.addLog(log("trace1").saying("test message").build());

        var bundle = storage.getTrace("trace1").orElseThrow();
        assertThat(bundle.capturedLogs().logs()).hasSize(1);
        assertThat(bundle.capturedLogs().logs().getFirst().message()).isEqualTo("test message");
    }

    @Test
    void aSetRequestIsStored() {
        storage.setRequest(RequestCompletedEvents.request("trace1")
                .path("/api/test")
                .controller("TestController", "test")
                .build());

        var bundle = storage.getTrace("trace1").orElseThrow();
        assertThat(bundle.request()).isNotNull();
        assertThat(bundle.request().path()).isEqualTo("/api/test");
    }

    @Test
    void aggregatesMultipleEventsForSameTrace() {
        storage.addSpan(spanIn("trace1", "span1"));
        storage.addSpan(
                span("span2").in("trace1").parent("span1").named("child").build());
        storage.addLog(log("trace1").saying("log1").build());
        storage.setRequest(RequestCompletedEvents.minimal("trace1"));

        var bundle = storage.getTrace("trace1").orElseThrow();
        assertThat(bundle.snapshot().spans()).hasSize(2);
        assertThat(bundle.capturedLogs().logs()).hasSize(1);
        assertThat(bundle.request()).isNotNull();
    }

    @Test
    void duplicateArtifactsPushingRawArrivalsPastTheCapDoNotTruncate() {
        // Cap of 2 real spans; five raw arrivals (root + a duplicated child pair, twice)
        // would overflow a cap enforced before deduplication but not one enforced after.
        InMemoryTraceStore capped = TraceStores.with(p -> p.setMaxSpansPerTrace(2));
        SpanData root = span("root").in("t1").named("GET /orders").build();
        SpanData duplicate =
                jdbcDuplicate("dup1", "query1", "SELECT 1").in("t1").build();
        SpanData realQuery =
                jdbcQuery("query1", "SELECT 1").in("t1").parent("root").build();

        capped.addSpan(root);
        capped.addSpan(duplicate);
        capped.addSpan(realQuery);

        var bundle = capped.getTrace("t1").orElseThrow();
        assertThat(bundle.snapshot().spans()).hasSize(2);
        assertThat(bundle.snapshot().droppedSpans()).isZero();
    }

    @Test
    void theBundleIsMarkedTruncatedOnceRealSpansExceedTheCap() {
        InMemoryTraceStore capped = TraceStores.with(p -> p.setMaxSpansPerTrace(2));
        for (int i = 1; i <= 3; i++) {
            capped.addSpan(span("s" + i).in("t1").named("op" + i).build());
        }

        var bundle = capped.getTrace("t1").orElseThrow();
        assertThat(bundle.snapshot().spans()).hasSize(2);
        assertThat(bundle.snapshot().droppedSpans()).isPositive();
    }

    @Test
    void anUnknownTraceIdYieldsAnEmptyTrace() {
        var bundle = storage.getTrace("unknown");

        assertThat(bundle).isEmpty();
    }

    @Test
    void errorSpanClassifiesTraceIntoErrorBucket() {
        storage.addSpan(errorSpan("t1"));

        assertThat(listedTraceIds(storage, TraceBucket.ERRORS, 10)).containsExactly("t1");
    }

    @Test
    void errorLogClassifiesTraceIntoErrorBucket() {
        storage.addLog(log("t1").at("ERROR").saying("boom").build());

        assertThat(listedTraceIds(storage, TraceBucket.ERRORS, 10)).containsExactly("t1");
    }

    /** The error can arrive on any span, not just the one that opens the trace. */
    @Test
    void aLateArrivingErrorSpanClassifiesTheTraceIntoTheErrorBucket() {
        storage.addSpan(spanIn("t1", "s1"));
        assertThat(storage.getTraces(TraceBucket.ERRORS, 10)).isEmpty();

        storage.addSpan(span("s2")
                .in("t1")
                .parent("s1")
                .named("failing-op")
                .exception("java.lang.RuntimeException", "boom")
                .build());

        assertThat(listedTraceIds(storage, TraceBucket.ERRORS, 10)).containsExactly("t1");
    }

    @Test
    void infoLogDoesNotClassifyTraceIntoErrorBucket() {
        storage.addLog(log("t1").saying("fine").build());

        assertThat(storage.getTraces(TraceBucket.ERRORS, 10)).isEmpty();
    }

    @Test
    void slowTraceClassifiedWhenTotalDurationReachesThreshold() {
        InMemoryTraceStore store = storeWithSlowThreshold(100);
        store.addSpan(span("s1").in("t1").at(START, Duration.ofMillis(150)).build());

        assertThat(listedTraceIds(store, TraceBucket.SLOW, 10)).containsExactly("t1");
    }

    @Test
    void fastTraceNotClassifiedAsSlow() {
        InMemoryTraceStore store = storeWithSlowThreshold(100);
        store.addSpan(span("s1").in("t1").at(START, Duration.ofMillis(50)).build());

        assertThat(store.getTraces(TraceBucket.SLOW, 10)).isEmpty();
    }

    @Test
    void slowDurationSpansMultipleSpans() {
        // two 60ms spans 60ms apart: total window 120ms >= 100ms threshold
        InMemoryTraceStore store = storeWithSlowThreshold(100);
        store.addSpan(span("s1").in("t1").at(START, Duration.ofMillis(60)).build());
        assertThat(store.getTraces(TraceBucket.SLOW, 10)).isEmpty();
        store.addSpan(span("s2")
                .in("t1")
                .parent("s1")
                .named("op2")
                .at(START.plusMillis(60), Duration.ofMillis(60))
                .build());

        assertThat(listedTraceIds(store, TraceBucket.SLOW, 10)).containsExactly("t1");
    }

    /**
     * A four-minute background task must not make the request that triggered it look slow.
     * The Slow bucket exists to surface work a caller waited for.
     */
    @Test
    void aTraceIsNotSlowOnAsyncWorkAlone() {
        InMemoryTraceStore store = storeWithSlowThreshold(1_000);
        store.addSpan(span("root").in("t1").at(START, Duration.ofMillis(50)).build());
        store.addSpan(asyncTask("async")
                .in("t1")
                .parent("root")
                .at(START.plusMillis(40), Duration.ofMinutes(4))
                .build());

        assertThat(store.getTraces(TraceBucket.SLOW, 10)).isEmpty();
    }

    @Test
    void aTraceIsStillSlowOnItsOwnSynchronousWork() {
        InMemoryTraceStore store = storeWithSlowThreshold(1_000);
        store.addSpan(span("root").in("t1").at(START, Duration.ofMillis(1_500)).build());
        store.addSpan(asyncTask("async")
                .in("t1")
                .parent("root")
                .at(START.plusMillis(100), Duration.ofMinutes(4))
                .build());

        assertThat(listedTraceIds(store, TraceBucket.SLOW, 10)).containsExactly("t1");
    }

    /** A standalone async trace is its own work, so its own duration is what counts. */
    @Test
    void aPurelyAsyncTraceIsSlowOnItsOwnDuration() {
        InMemoryTraceStore store = storeWithSlowThreshold(1_000);
        store.addSpan(
                asyncTask("async").in("t1").at(START, Duration.ofMillis(3_700)).build());

        assertThat(listedTraceIds(store, TraceBucket.SLOW, 10)).containsExactly("t1");
    }

    /**
     * The arrival order production really produces: a child of an async entry ends - and so
     * exports - before the entry it hangs under, and while that entry is missing nothing can
     * tell the child from synchronous work. Its window admits the trace to the Slow bucket,
     * and the entry's arrival takes the window back down to what the caller waited for, so
     * admission has to be reconsidered rather than only ever granted.
     */
    @Test
    void aTraceAdmittedByAnAsyncChildLeavesTheSlowBucketOnceItsEntryArrives() {
        InMemoryTraceStore store = storeWithSlowThreshold(1_000);
        store.addSpan(span("root")
                .in("t1")
                .named("GET /orders")
                .at(START, Duration.ofMillis(50))
                .build());
        store.addSpan(span("child")
                .in("t1")
                .parent("async")
                .named("enrich order")
                .at(START.plusMillis(100), Duration.ofSeconds(239))
                .build());
        assertThat(listedTraceIds(store, TraceBucket.SLOW, 10))
                .as("with its parent still missing, the child counts as work the caller waited for")
                .containsExactly("t1");

        store.addSpan(asyncTask("async")
                .in("t1")
                .parent("root")
                .at(START.plusMillis(40), Duration.ofMinutes(4))
                .build());

        assertThat(store.getTraces(TraceBucket.SLOW, 10)).isEmpty();
        assertThat(store.getTrace("t1").orElseThrow().snapshot().duration())
                .as("and the duration the listing reports agrees with the bucket it is no longer in")
                .isEqualTo(Duration.ofMillis(50));
    }

    /**
     * A truncated trace never drops out of Slow. The late entry shows "background" was async
     * work, but the evicted "slow" span is still time the caller waited for, so the trace stays
     * with the duration it was admitted by.
     */
    @Test
    void aTruncatedTraceStaysSlowWhenALateAsyncEntryArrives() {
        InMemoryTraceStore store = TraceStores.with(p -> {
            p.setSlowTraceThreshold(Duration.ofSeconds(1));
            p.setMaxSpansPerTrace(3);
        });
        store.addSpan(span("slow")
                .in("t1")
                .parent("root")
                .named("load orders")
                .at(START, Duration.ofMillis(1_500))
                .build());
        store.addSpan(span("quick")
                .in("t1")
                .parent("root")
                .named("audit")
                .at(START.plusMillis(10), Duration.ofMillis(10))
                .build());
        store.addSpan(span("background")
                .in("t1")
                .parent("async")
                .named("enrich order")
                .at(START.plusMillis(100), Duration.ofMillis(2_900))
                .build());
        store.addSpan(span("later")
                .in("t1")
                .parent("root")
                .named("render")
                .at(START.plusMillis(30), Duration.ofMillis(10))
                .build());
        store.addSpan(asyncTask("async")
                .in("t1")
                .parent("root")
                .at(START.plusMillis(90), Duration.ofMillis(3_010))
                .build());

        assertThat(listedTraceIds(store, TraceBucket.SLOW, 10)).containsExactly("t1");
        TraceData snapshot = store.getTrace("t1").orElseThrow().snapshot();
        assertThat(snapshot.droppedSpans()).isPositive();
        assertThat(snapshot.duration()).isEqualTo(Duration.ofMillis(1_500));
    }

    /** Nearly every trace is fast from its first span to its last, and none of them costs Slow's monitor a visit. */
    @Test
    void aSpanOfATraceNeverListedSlowLeavesTheSlowBucketAlone() {
        AtomicInteger slowRemovals = new AtomicInteger();
        InMemoryTraceStore counting = countingSlowRemovals(slowRemovals);

        counting.addSpan(fastSpan("query", "handler"));
        counting.addSpan(fastSpan("handler", "root"));
        counting.addSpan(spanIn("t1", "root"));

        assertThat(slowRemovals).hasValue(0);
        assertThat(counting.bucketsOf("t1")).isEmpty();
    }

    /** The span that takes a trace out of Slow is the last one to look there. */
    @Test
    void aTraceThatLeftSlowLeavesTheSlowBucketAloneFromThenOn() {
        AtomicInteger slowRemovals = new AtomicInteger();
        InMemoryTraceStore counting = countingSlowRemovals(slowRemovals);
        counting.addSpan(fastSpan("query", "handler"));
        counting.restoreBucket(TraceBucket.SLOW, List.of("t1"));

        counting.addSpan(fastSpan("handler", "root"));
        counting.addSpan(spanIn("t1", "root"));

        assertThat(slowRemovals).hasValue(1);
        assertThat(counting.bucketsOf("t1")).isEmpty();
    }

    /** A restore that lists a trace in Errors says nothing about Slow. */
    @Test
    void aTraceARestoreListedInErrorsLeavesTheSlowBucketAlone() {
        AtomicInteger slowRemovals = new AtomicInteger();
        InMemoryTraceStore counting = countingSlowRemovals(slowRemovals);
        counting.addSpan(fastSpan("handler", "root"));
        counting.restoreBucket(TraceBucket.ERRORS, List.of("t1"));

        counting.addSpan(spanIn("t1", "root"));

        assertThat(slowRemovals).hasValue(0);
        assertThat(counting.bucketsOf("t1")).containsExactly(TraceBucket.ERRORS);
    }

    /** A restore lists a trace in Slow without classifying it, and the trace must still be able to leave. */
    @Test
    void aTraceARestoreListedSlowLeavesSlowWhenItsNextSpanShowsItIsNot() {
        storage.addSpan(fastSpan("handler", "root"));
        storage.restoreBucket(TraceBucket.SLOW, List.of("t1"));
        assertThat(storage.bucketsOf("t1")).containsExactly(TraceBucket.SLOW);

        storage.addSpan(spanIn("t1", "root"));

        assertThat(storage.bucketsOf("t1")).isEmpty();
    }

    @Test
    void classificationIsIdempotent() {
        storage.addSpan(errorSpan("t1"));
        storage.addSpan(span("s2")
                .in("t1")
                .exception("java.lang.RuntimeException", "boom")
                .build());
        storage.addLog(log("t1").at("ERROR").saying("boom").build());

        assertThat(storage.getTraces(TraceBucket.ERRORS, 10)).hasSize(1);
    }

    @Test
    void getTracesAllReturnsNewestFirst() {
        storage.addSpan(spanIn("t1", "s1"));
        storage.addSpan(spanIn("t2", "s2"));

        assertThat(listedTraceIds(storage, TraceBucket.ALL, 10)).containsExactly("t2", "t1");
    }

    /** Two traces can enter a bucket at one listedAt; their entries never share a number. */
    @Test
    void numbersEveryBucketEntryApart() {
        storage.addLog(log("t1").build());
        storage.addLog(log("t2").build());
        storage.addSpan(errorSpan("t3"));

        List<ListedTrace> all = storage.getTraces(TraceBucket.ALL, 10);
        ListedTrace errorsEntry = storage.getTraces(TraceBucket.ERRORS, 10).getFirst();

        assertThat(all)
                .extracting(ListedTrace::sequence)
                .isSortedAccordingTo(Comparator.reverseOrder())
                .doesNotHaveDuplicates();
        assertThat(all.get(1).listedAt()).isEqualTo(all.get(2).listedAt());
        assertThat(errorsEntry.sequence()).isGreaterThan(all.getFirst().sequence());
    }

    @Test
    void getTracesAllBucketRespectsLimit() {
        for (int i = 0; i < 5; i++) {
            storage.addSpan(spanIn("trace-" + i, "span-" + i));
        }

        assertThat(listedTraceIds(storage, TraceBucket.ALL, 3)).containsExactly("trace-4", "trace-3", "trace-2");
    }

    @Test
    void getTracesErrorsBucketRespectsLimit() {
        for (int i = 0; i < 5; i++) {
            storage.addSpan(errorSpan("trace-" + i));
        }

        assertThat(listedTraceIds(storage, TraceBucket.ERRORS, 3)).containsExactly("trace-4", "trace-3", "trace-2");
    }

    @Test
    void getTraceCountPerBucket() {
        storage.addSpan(errorSpan("t1"));
        storage.addSpan(spanIn("t2", "s2"));

        assertThat(storage.getTraceCount(TraceBucket.ALL)).isEqualTo(2);
        assertThat(storage.getTraceCount(TraceBucket.ERRORS)).isEqualTo(1);
        assertThat(storage.getTraceCount(TraceBucket.SLOW)).isZero();
    }

    @Test
    void lastNEvictionDropsOldestErrorTrace() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxErrorTraces(2));
        store.addSpan(errorSpan("t1"));
        store.addSpan(errorSpan("t2"));
        store.addSpan(errorSpan("t3"));

        assertThat(listedTraceIds(store, TraceBucket.ERRORS, 10)).containsExactly("t3", "t2");
    }

    @Test
    void lastNEvictionDropsOldestSlowTrace() {
        InMemoryTraceStore store = TraceStores.with(p -> {
            p.setMaxSlowTraces(2);
            p.setSlowTraceThreshold(Duration.ofMillis(100));
        });
        for (String traceId : List.of("t1", "t2", "t3")) {
            store.addSpan(span(traceId + "-s")
                    .in(traceId)
                    .at(START, Duration.ofMillis(150))
                    .build());
        }

        assertThat(listedTraceIds(store, TraceBucket.SLOW, 10)).containsExactly("t3", "t2");
    }

    @Test
    void allBucketEvictsOldestTraceOnceFull() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxTraces(2));
        store.addSpan(spanIn("t1", "s1"));
        store.addSpan(spanIn("t2", "s2"));
        store.addSpan(spanIn("t3", "s3"));

        assertThat(listedTraceIds(store, TraceBucket.ALL, 10)).containsExactly("t3", "t2");
        assertThat(store.getTrace("t1")).isEmpty();
    }

    @Test
    void errorTraceSurvivesAllBucketEviction() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxTraces(1));
        store.addSpan(errorSpan("t1"));
        store.addSpan(spanIn("t2", "s2"));

        assertThat(listedTraceIds(store, TraceBucket.ALL, 10)).containsExactly("t2");
        assertThat(store.getTrace("t1")).isPresent();
        assertThat(store.getTraces(TraceBucket.ERRORS, 10)).hasSize(1);
    }

    @Test
    void lateEventAfterAllBucketEvictionReusesBucketBundle() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxTraces(1));
        store.addSpan(errorSpan("t1"));
        store.addSpan(spanIn("t2", "s2"));

        store.addLog(log("t1").saying("late").build());

        TraceDataBundle bundle = store.getTrace("t1").orElseThrow();
        assertThat(bundle.snapshot().spans()).hasSize(1); // original span still there - no fresh bundle
        assertThat(bundle.capturedLogs().logs()).hasSize(1);
        assertThat(store.getTraces(TraceBucket.ERRORS, 10)).hasSize(1);
    }

    /** All evicted the trace and Errors kept it; its next event lists it in All again, as a new entry. */
    @Test
    void aTraceEnteringABucketAgainGetsANewNumber() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxTraces(1));
        store.addSpan(errorSpan("t1"));
        store.addSpan(spanIn("t2", "s2"));
        long kept = store.getTraces(TraceBucket.ERRORS, 1).getFirst().sequence();

        store.addLog(log("t1").build());

        ListedTrace again = store.getTraces(TraceBucket.ALL, 1).getFirst();
        assertThat(again.bundle().traceId()).isEqualTo("t1");
        assertThat(again.sequence()).isGreaterThan(kept);
    }

    @Test
    void slowTraceSurvivesAllBucketEviction() {
        InMemoryTraceStore store = TraceStores.with(p -> {
            p.setMaxTraces(1);
            p.setSlowTraceThreshold(Duration.ofMillis(100));
        });
        store.addSpan(spanIn("t1", "s1")); // 100ms, on the threshold
        store.addSpan(span("s2").in("t2").at(START, Duration.ofMillis(10)).build());

        assertThat(listedTraceIds(store, TraceBucket.ALL, 10)).containsExactly("t2");
        assertThat(store.getTrace("t1")).isPresent();
        assertThat(listedTraceIds(store, TraceBucket.SLOW, 10)).containsExactly("t1");
    }

    /** A late event finds the bundle the Slow bucket kept and puts it back at the newest end of All. */
    @Test
    void lateEventAfterAllBucketEvictionReusesTheSlowBucketsBundle() {
        InMemoryTraceStore store = TraceStores.with(p -> {
            p.setMaxTraces(1);
            p.setSlowTraceThreshold(Duration.ofMillis(100));
        });
        store.addSpan(spanIn("t1", "s1"));
        store.addSpan(span("s2").in("t2").at(START, Duration.ofMillis(10)).build());

        store.addLog(log("t1").saying("late").build());

        TraceDataBundle bundle = store.getTrace("t1").orElseThrow();
        assertThat(bundle.snapshot().spans()).hasSize(1);
        assertThat(bundle.capturedLogs().logs()).hasSize(1);
        assertThat(listedTraceIds(store, TraceBucket.ALL, 10)).containsExactly("t1");
    }

    @Test
    void discardRemovesTheTraceFromEveryBucket() {
        InMemoryTraceStore store = storeWithSlowThreshold(100);
        store.addSpan(span("s1")
                .in("t1")
                .at(START, Duration.ofMillis(150))
                .exception("java.lang.RuntimeException", "boom")
                .build());
        store.addLog(log("t1").saying("probe").build());

        store.discard("t1");

        assertThat(store.getTrace("t1")).isEmpty();
        assertThat(store.getTraceCount(TraceBucket.ALL)).isZero();
        assertThat(store.getTraceCount(TraceBucket.ERRORS)).isZero();
        assertThat(store.getTraceCount(TraceBucket.SLOW)).isZero();
    }

    @Test
    void discardingAnUnknownTraceChangesNothing() {
        storage.addSpan(spanIn("t1", "s1"));

        storage.discard("unknown");

        assertThat(storage.getTraceCount(TraceBucket.ALL)).isEqualTo(1);
    }

    @Test
    void clearEmptiesEveryBucketAndTheUntracedLogs() {
        storage.addSpan(
                span("slow-s").in("slow").at(START, Duration.ofMillis(1_500)).build());
        storage.addSpan(errorSpan("failed"));
        storage.addLog(log("failed").at("ERROR").saying("boom").build());
        storage.addSpan(spanIn("plain", "plain-s"));
        storage.addLog(untraced().saying("startup").build());

        storage.clear();

        assertThat(storage.getTraceCount(TraceBucket.ALL)).isZero();
        assertThat(storage.getTraceCount(TraceBucket.ERRORS)).isZero();
        assertThat(storage.getTraceCount(TraceBucket.SLOW)).isZero();
        assertThat(List.of("slow", "failed", "plain"))
                .allSatisfy(traceId -> assertThat(storage.getTrace(traceId)).isEmpty());
        assertThat(storage.untracedLogs()).isEmpty();
        assertThat(storage.storedTraces()).isEmpty();
    }

    /** The request's child ended before the clear and goes with it; its root, ended after, is stored. */
    @Test
    void aTraceInFlightAcrossTheClearKeepsWhatArrivesAfter() {
        storage.addSpan(span("child")
                .in("t1")
                .parent("root")
                .named("SELECT orders")
                .tag("db.operation", "SELECT")
                .at(START.plusMillis(10), Duration.ofMillis(10))
                .build());

        storage.clear();
        storage.addSpan(span("root")
                .in("t1")
                .named("GET /orders")
                .at(START, Duration.ofMillis(100))
                .build());

        assertThat(storage.getTrace("t1"))
                .hasValueSatisfying(bundle -> assertThat(bundle.snapshot().spans())
                        .extracting(SpanData::spanId)
                        .containsExactly("root"));
    }

    /** Listing numbers keep rising across a clear, so a trace listed after it sorts above every row a reader saw before. */
    @Test
    void aTraceAfterTheClearListsAfterEveryEarlierOne() {
        storage.addSpan(spanIn("t1", "s1"));
        long beforeTheClear = storage.getTraces(TraceBucket.ALL, 1).getFirst().sequence();

        storage.clear();
        storage.addSpan(spanIn("t2", "s2"));

        assertThat(storage.getTraces(TraceBucket.ALL, 1).getFirst().sequence()).isGreaterThan(beforeTheClear);
    }

    @Test
    void logsAreCappedPerTrace() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxLogsPerTrace(3));
        for (int i = 1; i <= 5; i++) {
            store.addLog(log("t1").saying("log" + i).build());
        }

        var bundle = store.getTrace("t1").orElseThrow();
        assertThat(bundle.capturedLogs().logs())
                .extracting(LogCapturedEvent::message)
                .containsExactly("log3", "log4", "log5");
    }

    @Test
    void lowercaseErrorLogAfterNonErrorLogClassifiesTraceIntoErrorBucket() {
        storage.addLog(log("t1").saying("fine").build());
        storage.addLog(log("t1").at("error").saying("boom").build());

        assertThat(listedTraceIds(storage, TraceBucket.ERRORS, 10)).containsExactly("t1");
    }

    /** A 5xx answer fails the request whether or not the handler threw. */
    @Test
    void aServerSpanAnswering5xxListsItsTraceInErrors() {
        storage.addSpan(span("root")
                .in("t1")
                .kind(Span.Kind.SERVER)
                .tag("http.response.status_code", "503")
                .build());

        assertThat(listedTraceIds(storage, TraceBucket.ERRORS, 10)).containsExactly("t1");
    }

    /** A server span below the root answered this application's own call, and its 5xx fails the trace too. */
    @ParameterizedTest
    @CsvSource({"SERVER, true", "CLIENT, false"})
    void anInnerSpansFiveHundredFailsTheTraceOnlyFromAServerSpan(Span.Kind kind, boolean fails) {
        storage.addSpan(span("inner")
                .in("t1")
                .parent("root")
                .kind(kind)
                .tag("http.response.status_code", "503")
                .build());
        storage.addSpan(span("root")
                .in("t1")
                .kind(Span.Kind.SERVER)
                .tag("http.response.status_code", "200")
                .build());

        assertThat(storage.getTraceCount(TraceBucket.ERRORS)).isEqualTo(fails ? 1 : 0);
    }

    /** A 4xx is the caller's mistake, and a client span's 5xx a failure the application may have handled. */
    @ParameterizedTest
    @CsvSource({"SERVER, 404", "CLIENT, 503"})
    void otherAnswersStayOutOfErrors(Span.Kind kind, String status) {
        storage.addSpan(span("s")
                .in("t1")
                .kind(kind)
                .tag("http.response.status_code", status)
                .build());

        assertThat(storage.getTraces(TraceBucket.ERRORS, 10)).isEmpty();
    }

    /** All lists every trace, so naming it says nothing about this one. */
    @Test
    void bucketsOfNamesErrorsAndSlowOnly() {
        storage = storeWithSlowThreshold(100);
        storage.addSpan(span("root")
                .in("both")
                .at(0, 150)
                .exception("java.lang.IllegalStateException", "boom")
                .build());
        storage.addSpan(span("root").in("plain").at(0, 10).build());

        assertThat(storage.bucketsOf("both")).containsExactly(TraceBucket.ERRORS, TraceBucket.SLOW);
        assertThat(storage.bucketsOf("plain")).isEmpty();
        assertThat(storage.bucketsOf("unknown")).isEmpty();
    }

    /** An untraced ERROR line fails no trace, since it names none, and fills no bucket. */
    @Test
    void aLineWithoutATraceGoesToTheUntracedRingAndNoBucket() {
        storage.addLog(untraced().at("ERROR").saying("startup failed").build());

        assertThat(storage.untracedLogs()).extracting(LogCapturedEvent::message).containsExactly("startup failed");
        assertThat(storage.getTraceCount(TraceBucket.ALL)).isZero();
        assertThat(storage.getTraceCount(TraceBucket.ERRORS)).isZero();
    }

    @Test
    void aTracedLineStaysOutOfTheUntracedRing() {
        storage.addLog(log("t1").build());

        assertThat(storage.untracedLogs()).isEmpty();
        assertThat(storage.getTraceCount(TraceBucket.ALL)).isEqualTo(1);
    }

    @Test
    void theUntracedRingKeepsTheConfiguredNewest() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxUntracedLogs(2));
        store.addLog(untraced().saying("a").build());
        store.addLog(untraced().saying("b").build());
        store.addLog(untraced().saying("c").build());

        assertThat(store.untracedLogs()).extracting(LogCapturedEvent::message).containsExactly("b", "c");
    }

    /** One count across every trace and the untraced ring, in the order the store received the lines. */
    @Test
    void numbersEveryLineItKeepsInArrivalOrder() {
        storage.addLog(log("t1").saying("a").build());
        storage.addLog(untraced().saying("b").build());
        storage.addLog(log("t2").saying("c").build());
        storage.addLog(log("t1").saying("d").build());

        assertThat(storage.getTrace("t1").orElseThrow().capturedLogs().logs())
                .extracting(LogCapturedEvent::sequence)
                .containsExactly(1L, 4L);
        assertThat(storage.untracedLogs())
                .extracting(LogCapturedEvent::sequence)
                .containsExactly(2L);
        assertThat(storage.getTrace("t2").orElseThrow().capturedLogs().logs())
                .extracting(LogCapturedEvent::sequence)
                .containsExactly(3L);
    }

    /** t3 sits in All and Errors and is named once. t1 and t0 left All; only Errors keeps t1 and only Slow keeps t0. */
    @Test
    void storedTracesNameEveryListedTraceOnce() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxTraces(2));
        store.addSpan(span("t0-s").in("t0").at(START, Duration.ofMillis(1_500)).build());
        store.addSpan(errorSpan("t1"));
        store.addSpan(spanIn("t2", "s2"));
        store.addSpan(errorSpan("t3"));

        assertThat(store.storedTraces()).extracting(TraceDataBundle::traceId).containsExactly("t3", "t2", "t1", "t0");
    }

    /**
     * One step: a reader that comes in between storing a failing root and filing its trace in Errors
     * waits for the filing. The store pauses the writer before it files in Errors, so the writer stops
     * exactly at that step.
     */
    @Test
    void aReadWaitsForTheBucketsItsSpanFiledItIn() throws InterruptedException {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        InMemoryTraceStore store = pausingBeforeItFilesIn(TraceBucket.ERRORS, reached, release);
        // loads every class the read path touches, so no class-loading lock stands in for the span lock below
        store.addSpan(spanIn("warm-up", "s0"));
        store.getTrace("warm-up").orElseThrow().snapshot();
        CompletableFuture<TraceData> read = new CompletableFuture<>();
        Thread writer = Thread.ofPlatform()
                .start(() -> store.addSpan(span("root")
                        .in("t1")
                        .at(START, Duration.ofMillis(100))
                        .exception("IllegalStateException", "boom")
                        .build()));
        Thread reader;
        try {
            Latches.awaitQuietly(reached);
            reader = Thread.ofPlatform()
                    .start(() ->
                            read.complete(store.getTrace("t1").orElseThrow().snapshot()));
            await().until(() -> read.isDone() || Monitors.isWaitingFor(reader, writer));

            assertThat(read).as("read while the writer waits to file the trace").isNotDone();
        } finally {
            release.countDown();
        }
        assertThat(writer.join(Duration.ofSeconds(10))).as("writer finished").isTrue();
        assertThat(reader.join(Duration.ofSeconds(10))).as("reader finished").isTrue();

        assertThat(read.orTimeout(10, TimeUnit.SECONDS).join().failed()).isTrue();
        assertThat(store.bucketsOf("t1")).containsExactly(TraceBucket.ERRORS);
    }

    /** The same for an ERROR line on a trace already complete: the flag and the filing are one step. */
    @Test
    void aReadWaitsForTheErrorsBucketAnErrorLineFiledItIn() throws InterruptedException {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        InMemoryTraceStore store = pausingBeforeItFilesIn(TraceBucket.ERRORS, reached, release);
        store.addSpan(spanIn("t1", "root"));
        store.getTrace("t1").orElseThrow().snapshot();
        CompletableFuture<TraceData> read = new CompletableFuture<>();
        Thread writer = Thread.ofPlatform()
                .start(() -> store.addLog(log("t1").at("ERROR").build()));
        Thread reader;
        try {
            Latches.awaitQuietly(reached);
            reader = Thread.ofPlatform()
                    .start(() ->
                            read.complete(store.getTrace("t1").orElseThrow().snapshot()));
            await().until(() -> read.isDone() || Monitors.isWaitingFor(reader, writer));

            assertThat(read).as("read while the writer waits to file the trace").isNotDone();
        } finally {
            release.countDown();
        }
        assertThat(writer.join(Duration.ofSeconds(10))).as("writer finished").isTrue();
        assertThat(reader.join(Duration.ofSeconds(10))).as("reader finished").isTrue();

        assertThat(read.orTimeout(10, TimeUnit.SECONDS).join().failed()).isTrue();
        assertThat(store.bucketsOf("t1")).containsExactly(TraceBucket.ERRORS);
    }

    /**
     * The order that keeps the nesting free of deadlocks: a thread waiting for a bundle's span lock holds
     * no bucket's monitor. The writer is held inside the span lock at its Slow step; an ERROR line for the
     * same trace then waits for that lock, and must do so holding nothing.
     */
    @Test
    void nothingWaitsForABundleWhileHoldingABucket() throws InterruptedException {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        InMemoryTraceStore store = pausingBeforeItFilesIn(TraceBucket.SLOW, reached, release);
        store.addSpan(spanIn("warm-up", "s0"));
        store.addLog(log("warm-up").at("ERROR").build());
        long slowMs = new PeekabootTracingProperties().getSlowTraceThreshold().toMillis();
        Thread writer = Thread.ofPlatform()
                .start(() -> store.addSpan(span("root")
                        .in("t1")
                        .at(START, Duration.ofMillis(slowMs))
                        .build()));
        Thread logger;
        try {
            Latches.awaitQuietly(reached);
            logger = Thread.ofPlatform()
                    .start(() -> store.addLog(log("t1").at("ERROR").build()));
            await().until(() -> Monitors.isWaitingFor(logger, writer));

            assertThat(Monitors.heldBy(logger))
                    .as("monitors the waiting logger holds")
                    .isEmpty();
        } finally {
            release.countDown();
        }
        assertThat(writer.join(Duration.ofSeconds(10))).as("writer finished").isTrue();
        assertThat(logger.join(Duration.ofSeconds(10))).as("logger finished").isTrue();

        assertThat(store.bucketsOf("t1")).containsExactly(TraceBucket.ERRORS, TraceBucket.SLOW);
    }

    /** The run reports ready after its first traces exist; they learn its start all the same. */
    @Test
    void aTraceNamesTheStartItsRunReportsLater() {
        storage.addSpan(spanIn("startup", "s1"));
        storage.markRunStarted(LIVE_RUN);
        storage.addSpan(spanIn("request", "s2"));

        assertThat(storage.getTrace("startup").orElseThrow().snapshot().run()).isEqualTo(LIVE_RUN);
        assertThat(storage.getTrace("request").orElseThrow().snapshot().run()).isEqualTo(LIVE_RUN);
    }

    @Test
    void aRunKeepsTheFirstStartItReports() {
        storage.markRunStarted(LIVE_RUN);
        storage.markRunStarted(LIVE_RUN.plusSeconds(5));
        storage.addSpan(spanIn("t1", "s1"));

        assertThat(storage.getTrace("t1").orElseThrow().snapshot().run()).isEqualTo(LIVE_RUN);
    }

    /** Ending a run interrupts what of it never completed, and leaves the rest as it was. */
    @Test
    void anIncompleteTraceOfAnEndedRunIsInterrupted() {
        storage.beginRun(EARLIER_RUN);
        storage.addSpan(span("query")
                .in("cut-off")
                .parent("handler")
                .at(START, Duration.ofMillis(5))
                .build());
        storage.addSpan(spanIn("finished", "root"));
        storage.beginRun(null);

        TraceData cutOff = storage.getTrace("cut-off").orElseThrow().snapshot();
        TraceData finished = storage.getTrace("finished").orElseThrow().snapshot();
        assertThat(cutOff.interrupted()).isTrue();
        assertThat(storage.getTrace("cut-off").orElseThrow().listingRoots().interrupted())
                .isTrue();
        assertThat(cutOff.run()).isEqualTo(EARLIER_RUN);
        assertThat(finished.interrupted()).isFalse();
        assertThat(finished.run()).isEqualTo(EARLIER_RUN);
    }

    @Test
    void aTraceKnowsWhenALaterRunHasBegun() {
        storage.beginRun(EARLIER_RUN);
        storage.addSpan(spanIn("earlier", "root"));
        assertThat(storage.getTrace("earlier").orElseThrow().snapshot().runEnded())
                .isFalse();

        storage.beginRun(null);
        storage.addSpan(spanIn("live", "root"));

        assertThat(storage.getTrace("earlier").orElseThrow().snapshot().runEnded())
                .isTrue();
        assertThat(storage.getTrace("live").orElseThrow().snapshot().runEnded()).isFalse();
    }

    @Test
    void anIncompleteTraceOfTheRunInProgressIsNotInterrupted() {
        storage.addSpan(span("query")
                .in("running")
                .parent("handler")
                .at(START, Duration.ofMillis(5))
                .build());

        assertThat(storage.getTrace("running").orElseThrow().snapshot().interrupted())
                .isFalse();
    }

    /** The exporter numbers every run from 1; the store lifts each run's numbers past every earlier one's. */
    @Test
    void everyRunsSpansSortAfterTheEarlierRunsSpans() {
        storage.beginRun(EARLIER_RUN);
        storage.addSpan(span("a")
                .in("earlier")
                .at(START, Duration.ofMillis(5))
                .order(50)
                .build());
        storage.addSpan(span("b")
                .in("earlier-too")
                .at(START, Duration.ofMillis(5))
                .order(7)
                .build());
        storage.beginRun(null);
        storage.addSpan(
                span("c").in("live").at(START, Duration.ofMillis(5)).order(1).build());

        long earlier = storage.getTrace("earlier")
                .orElseThrow()
                .snapshot()
                .spans()
                .getFirst()
                .creationOrder();
        long live = storage.getTrace("live")
                .orElseThrow()
                .snapshot()
                .spans()
                .getFirst()
                .creationOrder();
        assertThat(earlier).isEqualTo(50);
        assertThat(live).isEqualTo(51);
    }

    /** Refused before the trace gets a bundle or the span a number; taken, it hangs, hence the timeout. */
    @Test
    void aSpanNamingItselfAsItsParentIsRefusedAndLeavesNothing() {
        SpanData selfParented =
                jdbcQuery("s1", "SELECT 1").in("refused").parent("s1").order(50).build();

        assertTimeoutPreemptively(
                Duration.ofSeconds(5),
                () -> assertThatIllegalArgumentException()
                        .isThrownBy(() -> storage.addSpan(selfParented))
                        .withMessage("span s1 names itself as its parent"));

        assertThat(storage.getTrace("refused")).isEmpty();
        storage.beginRun(null);
        storage.addSpan(span("live1").in("live").order(1).build());
        assertThat(storage.getTrace("live").orElseThrow().snapshot().spans())
                .extracting(SpanData::creationOrder)
                .containsExactly(1L);
    }

    /** A cap of 0 on Errors or Slow lists no trace there; the trace is stored in All and still says it failed. */
    @Test
    void aBucketCappedAtZeroListsNothing() {
        InMemoryTraceStore store = TraceStores.with(p -> {
            p.setMaxErrorTraces(0);
            p.setMaxSlowTraces(0);
        });

        store.addSpan(span("root")
                .in("t1")
                .at(START, Duration.ofSeconds(2))
                .exception("java.lang.RuntimeException", "boom")
                .build());

        assertThat(store.getTraceCount(TraceBucket.ERRORS)).isZero();
        assertThat(store.getTraceCount(TraceBucket.SLOW)).isZero();
        assertThat(store.bucketsOf("t1")).isEmpty();
        assertThat(store.getTrace("t1").orElseThrow().snapshot().failed()).isTrue();
    }

    /** A log cap of 0 trims every line as it arrives, and an ERROR line still files its trace in Errors. */
    @Test
    void aLogCapOfZeroKeepsNoLineAndStillFailsTheTrace() {
        InMemoryTraceStore store = TraceStores.with(p -> p.setMaxLogsPerTrace(0));

        store.addSpan(spanIn("t1", "s1"));
        store.addLog(log("t1").at("ERROR").saying("boom").build());

        CapturedLogs captured = store.getTrace("t1").orElseThrow().capturedLogs();
        assertThat(captured.logs()).isEmpty();
        assertThat(captured.droppedLogs()).isEqualTo(1);
        assertThat(store.bucketsOf("t1")).contains(TraceBucket.ERRORS);
    }

    private static InMemoryTraceStore countingSlowRemovals(AtomicInteger slowRemovals) {
        return new InMemoryTraceStore(new PeekabootTracingProperties()) {
            @Override
            void unfile(TraceBucket bucket, String traceId) {
                if (bucket == TraceBucket.SLOW) {
                    slowRemovals.incrementAndGet();
                }
                super.unfile(bucket, traceId);
            }
        };
    }

    /** A store whose writer, about to file a trace in {@code bucket}, reports it and waits for {@code release}. */
    private static InMemoryTraceStore pausingBeforeItFilesIn(
            TraceBucket bucket, CountDownLatch reached, CountDownLatch release) {
        return new InMemoryTraceStore(new PeekabootTracingProperties()) {
            @Override
            void file(TraceBucket filedIn, TraceDataBundle bundle) {
                if (filedIn == bucket) {
                    reached.countDown();
                    Latches.awaitQuietly(release);
                }
                super.file(filedIn, bundle);
            }
        };
    }

    private static InMemoryTraceStore storeWithSlowThreshold(long slowTraceThresholdMs) {
        return TraceStores.with(p -> p.setSlowTraceThreshold(Duration.ofMillis(slowTraceThresholdMs)));
    }

    /** The ids {@code store} lists in {@code bucket}, in listing order. */
    private static List<String> listedTraceIds(InMemoryTraceStore store, TraceBucket bucket, int limit) {
        return store.getTraces(bucket, limit).stream()
                .map(listed -> listed.bundle().traceId())
                .toList();
    }

    /** A 100ms span with nothing else about it. */
    private SpanData spanIn(String traceId, String spanId) {
        return span(spanId).in(traceId).at(START, Duration.ofMillis(100)).build();
    }

    /** A 10ms span of {@code t1} inside the 100ms of {@link #spanIn}, named after itself. */
    private static SpanData fastSpan(String spanId, String parentId) {
        return span(spanId)
                .in("t1")
                .parent(parentId)
                .named(spanId)
                .at(START.plusMillis(10), Duration.ofMillis(10))
                .build();
    }

    private static SpanData errorSpan(String traceId) {
        return span(traceId + "-s")
                .in(traceId)
                .exception("java.lang.RuntimeException", "boom")
                .build();
    }
}
