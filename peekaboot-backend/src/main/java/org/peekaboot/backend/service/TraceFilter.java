package org.peekaboot.backend.service;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.CallTypes;
import org.peekaboot.backend.analysis.RootActionTypes;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.domain.trace.TraceListParameters;
import org.peekaboot.backend.domain.trace.TraceOutcome;
import org.peekaboot.backend.domain.trace.TraceSummary;
import org.peekaboot.backend.problem.RequestParameters;
import org.peekaboot.backend.service.RowSources.RowSource;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.ListingRoots;
import org.peekaboot.backend.tracing.tags.HttpSpanTags;

/**
 * What a listing row has to match. A null component, and an empty {@code actionTypes}, match every
 * row. The root, request and start filters read the row's listing facts; {@code outcome} and
 * {@code minDurationMs} read them too on a whole trace's row, where they equal its summary's, and
 * read an async row's own summary, which only mapping its subtree gives.
 *
 * <p>The facts are read before the row is mapped. A trace still changing in between can be listed
 * under a filter its served summary no longer matches: in progress when the filter read it and
 * complete when mapped, or {@code OK} then and {@code ERROR} now. A failure never clears, so
 * {@code outcome=ERROR} never lists a trace that reads {@code OK}.
 *
 * @param actionTypes the root action types listed; a request naming none gets every type but
 *     {@code MAINTENANCE}, and {@code *} every type, the empty set here
 * @param callTypes the call types a row must hold a span of, any one of them; none lists every row
 * @param system the name of a system the row holds a counted call to, in either direction
 * @param failedSystem the name of a system the row holds a failed counted call to
 * @param consumedFrom the name of a broker the row holds a consumer span of
 * @param failedConsumedFrom the name of a broker the row holds a failed consumer span of
 * @param run the start of the run the row's trace belongs to
 * @param rootOperation part of the row's root span name or of a scheduled job's target, in any case
 * @param route the matched route pattern, exactly
 * @param pathPrefix the start of the request path as the row's summary serves it, after masking
 * @param statusCode the response status, exactly
 * @param outcome the row's {@code outcome}, an async row's own
 * @param minDurationMs the shortest {@code durationMs} listed, inclusive
 * @param window the row's {@code startTime}, half open
 */
record TraceFilter(
        Set<RootActionType> actionTypes,
        Set<CallType> callTypes,
        @Nullable String system,
        @Nullable String failedSystem,
        @Nullable String consumedFrom,
        @Nullable String failedConsumedFrom,
        @Nullable Instant run,
        @Nullable String rootOperation,
        @Nullable String route,
        @Nullable String pathPrefix,
        @Nullable Integer statusCode,
        @Nullable TraceOutcome outcome,
        @Nullable Integer minDurationMs,
        TimeWindow window) {

    /**
     * The types a request that names none asks for. A maintenance trace is upkeep no traced
     * work caused, such as a HikariCP refill acquiring a connection or a Redis client's
     * handshake and health check. Enough of
     * them arrive to drown everything else, so they are kept in the store but out of the
     * default view.
     */
    private static final Set<RootActionType> DEFAULT_VIEW_TYPES =
            Collections.unmodifiableSet(EnumSet.complementOf(EnumSet.of(RootActionType.MAINTENANCE)));

    /** The one {@code rootActionType} value that asks for every type, the hidden ones included. */
    private static final String EVERY_TYPE = "*";

    /** How a refusal lists {@link #EVERY_TYPE}, which a list of types refuses as one of its tokens. */
    private static final String EVERY_TYPE_ALONE = EVERY_TYPE + " on its own";

    private static final int LOWEST_STATUS = 100;
    private static final int HIGHEST_STATUS = 599;

    static TraceFilter of(TraceListParameters parameters) {
        String outcome = RequestParameters.text(parameters.outcome());
        return new TraceFilter(
                actionTypesOf(parameters.rootActionType()),
                callTypesOf(parameters.callType()),
                RequestParameters.text(parameters.system()),
                RequestParameters.text(parameters.failedSystem()),
                RequestParameters.text(parameters.consumedFrom()),
                RequestParameters.text(parameters.failedConsumedFrom()),
                RequestParameters.instant("run", parameters.run()),
                RequestParameters.text(parameters.rootOperation()),
                RequestParameters.routePattern("route", parameters.route()),
                RequestParameters.text(parameters.path()),
                RequestParameters.integer("statusCode", parameters.statusCode(), LOWEST_STATUS, HIGHEST_STATUS),
                outcome == null ? null : RequestParameters.enumValue("outcome", TraceOutcome.class, outcome),
                RequestParameters.integer("minDurationMs", parameters.minDurationMs(), 0, Integer.MAX_VALUE),
                TimeWindow.of(parameters.since(), parameters.until()));
    }

    /**
     * Parses a comma-separated list of {@link RootActionType} names, refusing a name it does
     * not know. A request that names no type asks for {@link #DEFAULT_VIEW_TYPES};
     * {@link #EVERY_TYPE} asks for every type, which is the empty set here since an empty set
     * filters nothing away.
     */
    private static Set<RootActionType> actionTypesOf(@Nullable String rootActionType) {
        if (rootActionType == null || rootActionType.isBlank()) {
            return DEFAULT_VIEW_TYPES;
        }
        if (EVERY_TYPE.equals(rootActionType.trim())) {
            return Set.of();
        }
        Set<RootActionType> types = EnumSet.noneOf(RootActionType.class);
        for (String token : rootActionType.split(",", -1)) {
            types.add(RequestParameters.enumValue("rootActionType", RootActionType.class, token, EVERY_TYPE_ALONE));
        }
        return Collections.unmodifiableSet(types);
    }

    /** Parses a comma-separated list of {@link CallType} names, refusing a name it does not know. */
    private static Set<CallType> callTypesOf(@Nullable String callType) {
        if (callType == null || callType.isBlank()) {
            return Set.of();
        }
        Set<CallType> types = EnumSet.noneOf(CallType.class);
        for (String token : callType.split(",", -1)) {
            types.add(RequestParameters.enumValue("callType", CallType.class, token));
        }
        return Collections.unmodifiableSet(types);
    }

    /** Whether the request narrowed the listing at all. A request naming no type still gets the default view's filter. */
    boolean filtersAnything() {
        return !actionTypes.isEmpty()
                || !callTypes.isEmpty()
                || !window.isOpen()
                || Stream.of(
                                system,
                                failedSystem,
                                consumedFrom,
                                failedConsumedFrom,
                                run,
                                rootOperation,
                                route,
                                pathPrefix,
                                statusCode,
                                outcome,
                                minDurationMs)
                        .anyMatch(Objects::nonNull);
    }

    /**
     * {@code resources} is asked for a row's path only while {@code pathPrefix} is set, for the row's calls
     * only while a system or a consumed-from broker is named, and for a summary only of an async row while
     * {@code outcome} or {@code minDurationMs} is set.
     */
    boolean admits(RowSource row, RowResources resources) {
        return matchesListingFacts(row, resources) && matchesCallTypes(row) && matchesSystems(row, resources);
    }

    private boolean matchesListingFacts(RowSource row, RowResources resources) {
        return matchesRoot(row.rootSpan())
                && matchesRequest(row, resources)
                && matchesTime(row)
                && matchesVerdict(row, resources);
    }

    private boolean matchesTime(RowSource row) {
        return window.contains(row.startTime())
                && (run == null || run.equals(row.bundle().runStart()));
    }

    /**
     * The type comes from {@link RootActionTypes}, as a mapped tree's does, so the verdict matches
     * what mapping the full tree would say. An empty type set and a null operation each filter
     * nothing away, and short-circuit before the classification a wildcard has no use for.
     */
    private boolean matchesRoot(@Nullable SpanData root) {
        return (actionTypes.isEmpty() || actionTypes.contains(RootActionTypes.of(root)))
                && (rootOperation == null || matchesRootOperation(root));
    }

    /**
     * The chip sends part of the root's name. The Scheduled Tasks tab sends a job's target, which
     * the name Spring gives the span does not hold, so the target is matched too. Any case.
     */
    private boolean matchesRootOperation(@Nullable SpanData root) {
        if (root == null) {
            return false;
        }
        String filter = rootOperation.toLowerCase(Locale.ROOT);
        return holds(root.name(), filter) || holds(RootActionTypes.scheduledTarget(root), filter);
    }

    private static boolean holds(@Nullable String text, String lowerCasePart) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(lowerCasePart);
    }

    /**
     * Read last, off the bundle's stored spans, which costs a pass over them. The type of each span is
     * the one mapping would give it, so a row that lists under a type shows a span of it.
     */
    private boolean matchesCallTypes(RowSource row) {
        return callTypes.isEmpty()
                || row.bundle()
                        .anySpan(
                                row.subtreeRootSpanId(),
                                (span, asyncEntry) -> callTypes.contains(CallTypes.of(span, asyncEntry)));
    }

    /** Read after the call types, as it takes the same pass over the row's spans. */
    private boolean matchesSystems(RowSource row, RowResources resources) {
        return matchesCalledSystems(row, resources) && matchesConsumedBrokers(row, resources);
    }

    private boolean matchesCalledSystems(RowSource row, RowResources resources) {
        return (system == null || resources.callsSystem(row, system, false))
                && (failedSystem == null || resources.callsSystem(row, failedSystem, true));
    }

    private boolean matchesConsumedBrokers(RowSource row, RowResources resources) {
        return (consumedFrom == null || resources.consumesFrom(row, consumedFrom, false))
                && (failedConsumedFrom == null || resources.consumesFrom(row, failedConsumedFrom, true));
    }

    /** The tags are empty on a row that answered no request, which no request filter admits. */
    private boolean matchesRequest(RowSource row, RowResources resources) {
        Map<String, String> tags = row.requestTags();
        return matchesRoute(tags) && matchesPath(row, resources) && matchesStatus(tags);
    }

    private boolean matchesRoute(Map<String, String> tags) {
        return route == null || route.equals(HttpSpanTags.route(tags));
    }

    /** Matched on the masked path: the stored one would confirm a guess at what the response hides. */
    private boolean matchesPath(RowSource row, RowResources resources) {
        return pathPrefix == null || startsWith(resources.pathOf(row), pathPrefix);
    }

    private static boolean startsWith(@Nullable String path, String prefix) {
        return path != null && path.startsWith(prefix);
    }

    private boolean matchesStatus(Map<String, String> tags) {
        return statusCode == null || statusCode.equals(HttpSpanTags.statusCode(tags));
    }

    private boolean matchesVerdict(RowSource row, RowResources resources) {
        if (!filtersVerdict()) {
            return true;
        }
        if (row.subtree()) {
            TraceSummary summary = resources.summaryOf(row);
            return matchesVerdict(summary.outcome(), summary.durationMs());
        }
        ListingRoots roots = row.roots();
        return matchesVerdict(outcomeOf(roots), roots.durationMs());
    }

    /** A whole trace's outcome off its listing facts, the one its summary serves. */
    static TraceOutcome outcomeOf(ListingRoots roots) {
        return TraceOutcome.of(roots.complete(), roots.interrupted(), roots.failed());
    }

    private boolean filtersVerdict() {
        return outcome != null || minDurationMs != null;
    }

    private boolean matchesVerdict(TraceOutcome rowOutcome, long durationMs) {
        return (outcome == null || outcome == rowOutcome) && (minDurationMs == null || durationMs >= minDurationMs);
    }
}
