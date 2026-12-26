package org.peekaboot.backend.sqlstudio.web;

import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.problem.ApiProblem;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceDataBundle;
import org.peekaboot.backend.tracing.store.TraceStore;

/**
 * Matches a traced query to this run's data sources, by the rule a call target uses, for a trace of any run. A call
 * target names the data source only for the run in progress, so SQL Studio asks here for a trace of an earlier run.
 */
public final class TracedDataSources {

    private final Supplier<@Nullable TraceStore> traces;
    private final Supplier<@Nullable DataSourceMatcher> matcher;

    /** Both are read on every call, so a store or matcher the application does not have is absent. */
    public TracedDataSources(Supplier<@Nullable TraceStore> traces, Supplier<@Nullable DataSourceMatcher> matcher) {
        this.traces = traces;
        this.matcher = matcher;
    }

    /** Not found where the store holds no such trace, or no SQL query of that id in it, as for an empty id. */
    MatchedDataSource match(String traceId, String spanId) {
        return Optional.ofNullable(traces.get())
                .flatMap(store -> store.getTrace(traceId))
                .map(TraceDataBundle::snapshot)
                .flatMap(trace -> trace.spans().stream()
                        .filter(span -> span.spanId().equals(spanId) && DbSpans.isSqlQuery(span))
                        .findFirst()
                        .map(span -> new MatchedDataSource(beanFor(span), trace.runEnded())))
                .orElseThrow(() ->
                        new ApiProblemException(ApiProblem.notFound("No SQL query " + spanId + " in trace " + traceId
                                + " in the store. The id is unknown, evicted or not a SQL query, or tracing is off.")));
    }

    private @Nullable String beanFor(SpanData span) {
        DataSourceMatcher found = matcher.get();
        return found == null
                ? null
                : found.resolve().beanFor(DbSpans.dataSourceName(span.tags())).orElse(null);
    }
}
