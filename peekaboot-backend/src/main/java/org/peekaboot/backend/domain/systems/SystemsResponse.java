package org.peekaboot.backend.domain.systems;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.systems.traffic.TrafficWindow;

/**
 * What the app talks to in one run: the ways traffic came in and the systems it called, with their numbers.
 *
 * @param run the start of the run shown, null for the running app before it reported ready
 * @param running whether the run shown is the running app's
 * @param runs the running app's start where known, then the start of each ended run the stored traces belong to,
 *     newest first
 * @param window the time the counters cover, null for an ended run, which has no counters
 * @param windows every window the counters keep
 * @param complete whether the numbers count every call, as the running app's counters do, rather than only the calls
 *     its stored traces hold
 * @param namesPending whether a listed caller's names are still being looked up
 */
public record SystemsResponse(
        @Nullable Instant run,
        boolean running,
        List<Instant> runs,
        @Nullable TrafficWindow window,
        List<String> windows,
        boolean complete,
        boolean namesPending,
        Incoming incoming,
        List<OutgoingSystem> outgoing) {

    public SystemsResponse {
        runs = List.copyOf(runs);
        windows = List.copyOf(windows);
        outgoing = List.copyOf(outgoing);
    }
}
