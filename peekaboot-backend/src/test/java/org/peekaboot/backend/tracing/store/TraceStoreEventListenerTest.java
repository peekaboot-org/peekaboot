package org.peekaboot.backend.tracing.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.peekaboot.backend.testsupport.Logs.log;
import static org.peekaboot.backend.testsupport.Spans.span;

import io.micrometer.tracing.Span;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.systems.traffic.LiveTraffic;
import org.peekaboot.backend.systems.traffic.TrafficKey;
import org.peekaboot.backend.systems.traffic.TrafficNumbers;
import org.peekaboot.backend.systems.traffic.TrafficWindow;
import org.peekaboot.backend.testsupport.RequestCompletedEvents;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.digest.ErrorDigest;
import org.peekaboot.backend.tracing.digest.ErrorDigestFile;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.event.SpanDataEvent;
import org.peekaboot.backend.tracing.event.TraceDiscardedEvent;
import org.peekaboot.backend.tracing.journal.TraceJournal;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.support.StaticApplicationContext;

class TraceStoreEventListenerTest {

    private InMemoryTraceStore store;
    private TraceStoreEventListener listener;
    private StaticApplicationContext ownContext;

    @BeforeEach
    void setUp() {
        store = TraceStores.withDefaults();
        ownContext = new StaticApplicationContext();
        listener = new TraceStoreEventListener(TraceInputs.into(store), store, ownContext, TrafficFeed.NONE);
    }

    private static LiveTraffic readyTraffic() {
        LiveTraffic traffic = new LiveTraffic(
                Clock.fixed(Instant.parse("2026-12-30T10:00:00Z"), ZoneOffset.UTC),
                new SpanSystems(new MaskingEngine()),
                new DeclaredSystems(List::of, () -> null, List::of, List::of, () -> 0));
        traffic.markReady();
        return traffic;
    }

    private static SpanData statement(String traceId) {
        return span("statement-" + traceId)
                .in(traceId)
                .parent("root")
                .kind(Span.Kind.CLIENT)
                .tag("db.query.text", "select 1")
                .tag("jdbc.datasource.pool", "orders-db")
                .build();
    }

    private static long callsCounted(LiveTraffic traffic) {
        TrafficNumbers numbers =
                traffic.numbers(TrafficWindow.RUN).get(new TrafficKey.Outgoing(SystemKey.sqlPool("orders-db")));
        return numbers == null ? 0 : numbers.calls();
    }

    /** The ready event goes the same way, so the trace journal's restore gate holds it back like any input. */
    @Test
    void handsTheReadyEventOnAsAnInput() {
        List<TraceInput> handedOn = new ArrayList<>();
        TraceStoreEventListener recording =
                new TraceStoreEventListener(handedOn::add, store, ownContext, TrafficFeed.NONE);
        ApplicationReadyEvent ready =
                new ApplicationReadyEvent(new SpringApplication(), new String[0], ownContext, Duration.ZERO);

        recording.onApplicationReady(ready);

        assertThat(handedOn).containsExactly(new TraceInput.RunStarted(Instant.ofEpochMilli(ready.getTimestamp())));
    }

    @Test
    void onSpanDataForwardsSpanToStore() {
        listener.onSpanData(new SpanDataEvent(span("span1").order(1).build()));

        assertThat(store.getTrace("trace1")).isPresent();
    }

    @Test
    void onLogCapturedForwardsLogToStore() {
        listener.onLogCaptured(log("trace1").build());

        assertThat(store.getTrace("trace1").orElseThrow().capturedLogs().logs()).hasSize(1);
    }

    @Test
    void onRequestCompletedForwardsRequestToStore() {
        RequestCompletedEvent event = RequestCompletedEvents.minimal("trace1");

        listener.onRequestCompleted(event);

        assertThat(store.getTrace("trace1").orElseThrow().request()).isSameAs(event);
    }

    @Test
    void onTraceDiscardedRemovesTheTraceFromTheStore() {
        listener.onSpanData(new SpanDataEvent(span("span1").build()));

        listener.onTraceDiscarded(new TraceDiscardedEvent("trace1", null));

        assertThat(store.getTrace("trace1")).isEmpty();
    }

    /** A parentless excluded root began the trace itself, so nothing under its id is another request's. */
    @Test
    void aTraceAnExcludedRootBeganIsDiscardedWhateverItHolds() {
        listener.onSpanData(
                new SpanDataEvent(span("foreign").parent("elsewhere").build()));

        listener.onTraceDiscarded(new TraceDiscardedEvent("trace1", null));

        assertThat(store.getTrace("trace1")).isEmpty();
    }

    /** {@code S} is the probe's skipped server span: what the health check stored hangs from it and goes with it. */
    @Test
    void aProbeContinuingARemoteCallerIsDiscarded() {
        listener.onSpanData(new SpanDataEvent(span("child").parent("S").build()));

        listener.onTraceDiscarded(new TraceDiscardedEvent("trace1", "S"));

        assertThat(store.getTrace("trace1")).isEmpty();
    }

    /** Its inner server span continues a remote caller as a probe's does, and the caller is the request itself. */
    @Test
    void aRequestThatCalledItsOwnExcludedPathKeepsItsTrace() {
        listener.onSpanData(new SpanDataEvent(span("child").parent("S").build()));
        listener.onLogCaptured(log("trace1").inSpan("outer-handler").at("ERROR").build());

        listener.onTraceDiscarded(new TraceDiscardedEvent("trace1", "S"));

        assertThat(store.getTrace("trace1")).isPresent();
        assertThat(store.bucketsOf("trace1")).contains(TraceBucket.ERRORS);
    }

    /** The run starts at the ready event's own timestamp, the instant the lifecycle log stamps it with. */
    @Test
    void theReadyEventOfItsOwnContextStartsTheRun() {
        listener.onSpanData(new SpanDataEvent(span("span1").build()));
        ApplicationReadyEvent ready =
                new ApplicationReadyEvent(new SpringApplication(), new String[0], ownContext, Duration.ZERO);

        listener.onApplicationReady(ready);

        assertThat(store.getTrace("trace1").orElseThrow().snapshot().run())
                .isEqualTo(Instant.ofEpochMilli(ready.getTimestamp()));
    }

    /** A child context's ready event reaches its parent's listeners too, and names another start. */
    @Test
    void anotherContextsReadyEventStartsNothing() {
        listener.onSpanData(new SpanDataEvent(span("span1").build()));

        listener.onApplicationReady(new ApplicationReadyEvent(
                new SpringApplication(), new String[0], new StaticApplicationContext(), Duration.ZERO));

        assertThat(store.getTrace("trace1").orElseThrow().snapshot().run()).isNull();
    }

    @Test
    void liveSpansFeedTheCounters() {
        LiveTraffic traffic = readyTraffic();
        TraceStoreEventListener counting =
                new TraceStoreEventListener(TraceInputs.into(store), store, ownContext, traffic);

        counting.onSpanData(new SpanDataEvent(statement("trace1")));

        assertThat(callsCounted(traffic)).isEqualTo(1);
        assertThat(store.getTrace("trace1")).isPresent();
    }

    /** The probe's statement was counted before its excluded request ended; the discard takes it back. */
    @Test
    void aDiscardedTraceTakesBackTheCallsItCounted() {
        LiveTraffic traffic = readyTraffic();
        TraceStoreEventListener counting =
                new TraceStoreEventListener(TraceInputs.into(store), store, ownContext, traffic);
        counting.onSpanData(new SpanDataEvent(statement("trace1")));

        counting.onTraceDiscarded(new TraceDiscardedEvent("trace1", null));

        assertThat(callsCounted(traffic)).isZero();
    }

    /** The store keeps the trace, whose statement lies outside the excluded span, so its call stays counted. */
    @Test
    void aRequestThatCalledItsOwnExcludedPathKeepsItsCalls() {
        LiveTraffic traffic = readyTraffic();
        TraceStoreEventListener counting =
                new TraceStoreEventListener(TraceInputs.into(store), store, ownContext, traffic);
        counting.onSpanData(new SpanDataEvent(statement("trace1")));

        counting.onTraceDiscarded(new TraceDiscardedEvent("trace1", "S"));

        assertThat(store.getTrace("trace1")).isPresent();
        assertThat(callsCounted(traffic)).isEqualTo(1);
    }

    @Test
    void aCompletedRequestReachesTheFeedAndTheStore() {
        List<RequestCompletedEvent> fed = new ArrayList<>();
        TrafficFeed recording = new TrafficFeed() {
            @Override
            public void spanFinished(SpanData span) {}

            @Override
            public void requestCompleted(RequestCompletedEvent request) {
                fed.add(request);
            }

            @Override
            public void traceDiscarded(String traceId) {}
        };
        TraceStoreEventListener feeding =
                new TraceStoreEventListener(TraceInputs.into(store), store, ownContext, recording);
        RequestCompletedEvent event = RequestCompletedEvents.minimal("trace1");

        feeding.onRequestCompleted(event);

        assertThat(fed).containsExactly(event);
        assertThat(store.getTrace("trace1").orElseThrow().request()).isSameAs(event);
    }

    /**
     * The restore replays the ended run's spans into the store, past this listener, so they never reach the
     * current run's counters. The live span is counted, and seen in the store only once the restore is done.
     */
    @Test
    void journalReplayFeedsNoCounter(@TempDir Path dir) {
        PeekabootProperties.Storage.Traces settings =
                new PeekabootProperties().getStorage().getTraces();
        PeekabootTracingProperties tracing = new PeekabootTracingProperties();
        InMemoryTraceStore ended = TraceStores.withDefaults();
        try (TraceJournal journal = TraceJournal.start(
                ended, TraceInputs.into(ended), new ErrorDigestFile(dir, new ErrorDigest()), dir, settings, tracing)) {
            new TraceStoreEventListener(journal, ended, ownContext, TrafficFeed.NONE)
                    .onSpanData(new SpanDataEvent(statement("ended")));
        }
        InMemoryTraceStore restored = TraceStores.withDefaults();
        LiveTraffic traffic = readyTraffic();

        try (TraceJournal journal = TraceJournal.start(
                restored,
                TraceInputs.into(restored),
                new ErrorDigestFile(dir, new ErrorDigest()),
                dir,
                settings,
                tracing)) {
            new TraceStoreEventListener(journal, restored, ownContext, traffic)
                    .onSpanData(new SpanDataEvent(statement("live")));
            await().atMost(Duration.ofSeconds(5))
                    .until(() -> restored.getTrace("live").isPresent());
        }

        assertThat(restored.getTrace("ended")).isPresent();
        assertThat(callsCounted(traffic)).isEqualTo(1);
    }
}
