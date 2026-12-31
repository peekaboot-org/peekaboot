package org.peekaboot.backend.systems;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.domain.trace.TraceOutcome;

/**
 * The {@code /peekaboot/api/traces} queries behind the numbers of one run, built here so a client follows them
 * without knowing the filters. A row's failed calls link to the traces holding a failed call where the filter can
 * say so, and for incoming traffic to the failed traces, the nearest filter the listing has.
 */
final class TraceLinks {

    private static final String RUN = "run";
    private static final String ROOT_ACTION_TYPE = "rootActionType";
    private static final String OUTCOME = "outcome";

    private final @Nullable String run;

    /** @param run the run's start, null while the running app has not reported ready, which lists every run */
    TraceLinks(@Nullable Instant run) {
        this.run = run == null ? null : run.toString();
    }

    /** The queries behind one row's numbers. */
    record Links(Map<String, String> traces, Map<String, String> failedTraces) {}

    /** Calls to {@code system} either way, a message sent or received included. */
    Links system(String system) {
        return new Links(query("system", system), query("failedSystem", system));
    }

    Links consumedFrom(String broker) {
        return new Links(query("consumedFrom", broker), query("failedConsumedFrom", broker));
    }

    Links httpApi() {
        return incoming(query(ROOT_ACTION_TYPE, RootActionType.HTTP_REQUEST.name()));
    }

    /** By the route alone: the listing has no method filter. */
    Links route(String route) {
        return incoming(query("route", route));
    }

    Links scheduled() {
        return incoming(query(ROOT_ACTION_TYPE, RootActionType.SCHEDULED_JOB.name()));
    }

    private static Links incoming(Map<String, String> traces) {
        return new Links(traces, failed(traces));
    }

    private static Map<String, String> failed(Map<String, String> traces) {
        Map<String, String> failed = new LinkedHashMap<>(traces);
        failed.put(OUTCOME, TraceOutcome.ERROR.name());
        return Collections.unmodifiableMap(failed);
    }

    private Map<String, String> query(String... namesAndValues) {
        Map<String, String> query = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            query.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        if (run != null) {
            query.put(RUN, run);
        }
        return Collections.unmodifiableMap(query);
    }
}
