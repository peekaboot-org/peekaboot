package org.peekaboot.backend.systems;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.domain.systems.HttpApiEntry;
import org.peekaboot.backend.domain.systems.Incoming;
import org.peekaboot.backend.domain.systems.OutgoingSystem;
import org.peekaboot.backend.domain.systems.SystemsResponse;
import org.peekaboot.backend.problem.ApiProblem;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.callers.CallerRow;
import org.peekaboot.backend.systems.callers.Callers;
import org.peekaboot.backend.systems.callers.SharedAddresses;
import org.peekaboot.backend.systems.traffic.LiveTraffic;
import org.peekaboot.backend.systems.traffic.StoredTraffic;
import org.peekaboot.backend.systems.traffic.TrafficWindow;
import org.peekaboot.backend.tracing.store.TraceDataBundle;
import org.peekaboot.backend.tracing.store.TraceStore;

/**
 * What the app talks to in one run, every number and name finished here, so a client shows exactly what the Systems
 * tab shows. The running app's numbers are its counters, complete in the window. An ended run has no counters and no
 * configuration left, so its numbers, names and callers come from its stored traces alone.
 *
 * <p>Each stored count is taken over the traces the listing lists by default, with the configuration the listing
 * judges the run's rows with, so it equals the rows its link lists.
 */
public final class SystemsService {

    private static final List<String> WINDOWS =
            Arrays.stream(TrafficWindow.values()).map(TrafficWindow::wireName).toList();

    private final SystemCatalogues catalogues;
    private final LiveTraffic live;
    private final Supplier<@Nullable TraceStore> store;
    private final ReverseDns dns;

    /**
     * Reads the store on every request.
     *
     * @param store the trace store, null while the app has none
     */
    public SystemsService(
            SystemCatalogues catalogues, LiveTraffic live, Supplier<@Nullable TraceStore> store, ReverseDns dns) {
        this.catalogues = catalogues;
        this.live = live;
        this.store = store;
        this.dns = dns;
    }

    /**
     * The incoming and outgoing traffic of one run.
     *
     * @param run the start of the run to show, null for the running app's
     * @param window the time the running app's counters cover; an ended run has none
     * @throws ApiProblemException a 404 where {@code run} is neither the running app's nor one the stored traces
     *     belong to
     */
    public SystemsResponse systems(@Nullable Instant run, TrafficWindow window) {
        StoredRuns stored = StoredRuns.of(store.get());
        if (run == null || run.equals(stored.current())) {
            return runningApp(stored, window);
        }
        if (!stored.runs().contains(run)) {
            throw new ApiProblemException(ApiProblem.notFound("No run started at " + run
                    + ": neither the running application nor a run the stored traces belong to."));
        }
        return endedRun(stored, run);
    }

    /** Idle reads the whole run, so a system called before the window is not idle. */
    private SystemsResponse runningApp(StoredRuns stored, TrafficWindow window) {
        SystemCatalogue catalogue = catalogues.current();
        StoredTraffic storedTraffic =
                StoredTraffic.of(stored.ofRunningApp(), catalogues.configurationFor(false), catalogues.spanSystems());
        TraceLinks links = new TraceLinks(stored.current());
        RunTraffic inWindow = new RunTraffic(live.numbers(window), storedTraffic, links);
        RunTraffic wholeRun = new RunTraffic(live.numbers(TrafficWindow.RUN), storedTraffic, links);
        Map<SystemKey, Set<Topic>> topics = live.topics();
        return response(
                stored,
                stored.current(),
                window,
                IncomingRows.of(inWindow, catalogue, topics, SharedAddresses.judge(live.callers(window), dns)),
                OutgoingRows.of(catalogue, inWindow, topics, wholeRun.systemsCalled()));
    }

    private SystemsResponse endedRun(StoredRuns stored, Instant run) {
        SystemCatalogue catalogue = catalogues.perRequest().forRun(run, true);
        List<TraceDataBundle> ofRun = stored.ofEndedRun(run);
        StoredTraffic storedTraffic =
                StoredTraffic.of(ofRun, catalogues.configurationFor(true), catalogues.spanSystems());
        RunTraffic traffic = RunTraffic.ofStored(storedTraffic, new TraceLinks(run));
        Callers callers = SharedAddresses.judge(StoredRuns.callers(ofRun), dns);
        return response(
                stored,
                run,
                null,
                IncomingRows.of(traffic, catalogue, storedTraffic.topics(), callers),
                OutgoingRows.of(catalogue, traffic, storedTraffic.topics(), null));
    }

    /** @param window the counters' window, null for an ended run, whose numbers are its stored traces' */
    private static SystemsResponse response(
            StoredRuns stored,
            @Nullable Instant run,
            @Nullable TrafficWindow window,
            Incoming incoming,
            List<OutgoingSystem> outgoing) {
        boolean running = window != null;
        HttpApiEntry http = incoming.http();
        boolean namesPending = http != null && http.callers().listed().stream().anyMatch(CallerRow::namesPending);
        return new SystemsResponse(
                run, running, stored.runs(), window, WINDOWS, running, namesPending, incoming, outgoing);
    }
}
