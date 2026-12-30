package org.peekaboot.backend.systems;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.CallTypes;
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

    /**
     * @param seenThisRun the systems this run's spans have named so far
     * @param store the trace store, null while the app has none; read when a catalogue is asked for
     */
    public SystemCatalogues(
            DeclaredSystems declared,
            SpanSystems spans,
            Supplier<Map<SystemKey, SystemDetails>> seenThisRun,
            Supplier<@Nullable TraceStore> store) {
        this.declared = declared;
        this.spans = spans;
        this.seenThisRun = seenThisRun;
        this.store = store;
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

    /** A view for one request, which builds each run's catalogue once. Not thread-safe. */
    public PerRequest perRequest() {
        return new PerRequest();
    }

    private static boolean startsAsyncSubtree(SpanData span, TraceData trace) {
        return trace.asyncSpanIds().contains(span.spanId())
                && !trace.asyncSpanIds().contains(span.parentId());
    }

    public final class PerRequest {

        private @Nullable SystemCatalogue current;
        private final Map<Optional<Instant>, SystemCatalogue> ended = new HashMap<>();

        private PerRequest() {}

        /** The running app's catalogue unless {@code ended}, else the one of the ended run that began at {@code run}. */
        public SystemCatalogue forRun(@Nullable Instant run, boolean ended) {
            if (!ended) {
                if (current == null) {
                    current = current();
                }
                return current;
            }
            return this.ended.computeIfAbsent(Optional.ofNullable(run), key -> endedRun(run));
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
    }
}
