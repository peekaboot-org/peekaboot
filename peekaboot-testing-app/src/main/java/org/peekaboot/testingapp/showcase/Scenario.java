package org.peekaboot.testingapp.showcase;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

public record Scenario(
        String id,
        Theme theme,
        String title,
        String description,
        List<String> chips,
        @Nullable Run run,
        @Nullable Page page,
        Focus focus,
        @Nullable LatestRun latestRun) {

    public enum TraceSource {
        SERVER_TIMING,
        RESPONSE_BODY
    }

    public record Run(
            String method, String path, @Nullable String jsonBody, int expectedStatus, TraceSource traceSource) {}

    /** href opens the page; route (a PathPattern) and query pick the scenario whose banner a page shows. */
    public record Page(String href, String route, Map<String, String> query) {}

    /** rules: "|"-separated, tried in order; tab: spans, queries, logs or request, opened when no rule finds a span. */
    public record Focus(String rules, String tab) {}

    public record LatestRun(String rootActionType, String rootOperation, String schedule) {}
}
