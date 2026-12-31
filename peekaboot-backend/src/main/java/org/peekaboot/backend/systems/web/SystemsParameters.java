package org.peekaboot.backend.systems.web;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.problem.RequestParameters;
import org.peekaboot.backend.systems.traffic.TrafficWindow;

/**
 * The query parameters of {@code /peekaboot/api/systems} as the request sent them, each null where it is absent. A
 * value that cannot be read is refused with a 400 naming it.
 *
 * @param run the start of the run to show, an ISO-8601 instant; the running app's where absent
 * @param window the time the counters cover; the last 15 minutes where absent
 */
public record SystemsParameters(
        @Nullable String run, @Nullable String window) {

    private static final TrafficWindow DEFAULT_WINDOW = TrafficWindow.LAST_15_MINUTES;

    @Nullable
    Instant runStart() {
        return RequestParameters.instant("run", run);
    }

    TrafficWindow trafficWindow() {
        String present = RequestParameters.text(window);
        return present == null ? DEFAULT_WINDOW : TrafficWindow.of(present.strip());
    }
}
