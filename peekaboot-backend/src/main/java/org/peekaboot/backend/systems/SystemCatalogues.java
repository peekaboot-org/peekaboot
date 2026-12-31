package org.peekaboot.backend.systems;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.CallTypes;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceData;
import org.peekaboot.backend.tracing.store.TraceDataBundle;
import org.peekaboot.backend.tracing.store.TraceStore;

/**
 * The catalogue of the running app, and of each ended run as its stored traces alone give it, since the
 * configuration that run had is gone.
 */
public final class SystemCatalogues {

    /** No configuration, no traffic and no store: the catalogue of a user that never serves targets. */
    public static final SystemCatalogues NONE = new SystemCatalogues(
            new DeclaredSystems(List::of, () -> null, List::of, List::of, () -> 0),
            new SpanSystems(new MaskingEngine()),
            Map::of,
            () -> null);

    private final DeclaredSystems declared;
    private final SpanSystems spans;
    private final Supplier<Map<SystemKey, SystemDetails>> seenThisRun;
    private final Supplier<@Nullable TraceStore> store;
    private final @Nullable Map<RunKey, SystemCatalogue> rememberedForRequest;

    /**
     * @param seenThisRun the systems this run's spans have named so far
     * @param store the trace store, null while the app has none; read when a catalogue is asked for
     */
    public SystemCatalogues(
            DeclaredSystems declared,
            SpanSystems spans,
            Supplier<Map<SystemKey, SystemDetails>> seenThisRun,
            Supplier<@Nullable TraceStore> store) {
        this(declared, spans, seenThisRun, store, null);
    }

    private SystemCatalogues(
            DeclaredSystems declared,
            SpanSystems spans,
            Supplier<Map<SystemKey, SystemDetails>> seenThisRun,
            Supplier<@Nullable TraceStore> store,
            @Nullable Map<RunKey, SystemCatalogue> rememberedForRequest) {
        this.declared = declared;
        this.spans = spans;
        this.seenThisRun = seenThisRun;
        this.store = store;
        this.rememberedForRequest = rememberedForRequest;
    }

    public SystemCatalogue current() {
        return SystemCatalogue.of(declared.current().declared(), seenThisRun.get());
    }

    /** From the stored traces alone, so a configuration the run no longer has never names anything. */
    public SystemCatalogue ofEndedRun(List<TraceData> storedOfRun) {
        Map<SystemKey, SystemDetails> seen = new LinkedHashMap<>();
        for (TraceData trace : storedOfRun) {
            for (SpanData span : trace.spans()) {
                SystemCall call = SpanSystems.isUpkeep(span)
                        ? null
                        : spans.of(span, CallTypes.of(span, startsAsyncSubtree(span, trace)), SystemConfiguration.NONE);
                if (call != null) {
                    seen.merge(call.key(), call.seen(), SystemDetails::orElse);
                }
            }
        }
        return SystemCatalogue.of(List.of(), seen);
    }

    /** What span classification reads: nothing for an ended run, which has no configuration. */
    public SystemConfiguration configurationFor(boolean runEnded) {
        return runEnded ? SystemConfiguration.NONE : declared.current();
    }

    /** The classification behind every count, for a count that judges spans itself. */
    public SpanSystems spanSystems() {
        return spans;
    }

    /** The system {@code span} called, classified as the live counters and the stored counts classify it. */
    public @Nullable SystemCall systemCalledBy(SpanData span, CallType type, SystemConfiguration configuration) {
        return spans.of(span, type, configuration);
    }

    /** A view for one request, which builds each run's catalogue once. Not thread-safe. */
    public SystemCatalogues perRequest() {
        return new SystemCatalogues(declared, spans, seenThisRun, store, new HashMap<>());
    }

    /**
     * The running app's catalogue unless {@code ended}, else the one of the ended run that began at {@code run}.
     * Built afresh by each call, except in a {@link #perRequest} view, which builds each one once.
     */
    public SystemCatalogue forRun(@Nullable Instant run, boolean ended) {
        if (rememberedForRequest == null) {
            return ended ? endedRun(run) : current();
        }
        return rememberedForRequest.computeIfAbsent(
                new RunKey(ended, ended ? run : null), key -> ended ? endedRun(run) : current());
    }

    private SystemCatalogue endedRun(@Nullable Instant run) {
        TraceStore traces = store.get();
        if (traces == null) {
            return SystemCatalogue.of(List.of(), Map.of());
        }
        return ofEndedRun(traces.storedTraces().stream()
                .filter(TraceDataBundle::runEnded)
                .filter(bundle -> Objects.equals(bundle.runStart(), run))
                .map(TraceDataBundle::snapshot)
                .toList());
    }

    private record RunKey(boolean ended, @Nullable Instant run) {}

    private static boolean startsAsyncSubtree(SpanData span, TraceData trace) {
        return trace.asyncSpanIds().contains(span.spanId())
                && !trace.asyncSpanIds().contains(span.parentId());
    }
}
