package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.tags.AsyncTaskMarker;
import tools.jackson.databind.JsonNode;

/**
 * A dashboard link that names a span ({@code #traces/<id>/spans?span=<spanId>}) opens the trace
 * on that span: the rows above it expand and it takes the same flash and focus a cross-link jump
 * gives. /orders/enrich?notify=true is the fixture because its async entry span starts collapsed
 * and holds a second task.
 */
class SpanDeepLinkIT extends TraceOverlayTestBase {

    /** Both tasks' spans are stored: the nested one ends last, so nothing of the trace is still to come. */
    private static final String BOTH_ASYNC_TASKS = "trace => { const count = span => !span ? 0 :"
            + " (span.name === '" + AsyncTaskMarker.CONTEXTUAL_NAME + "' ? 1 : 0)"
            + " + (span.children || []).reduce((n, c) => n + count(c), 0);"
            + " return count(trace.data.rootSpan) >= 2; }";

    /** {@code outer} is the async entry span, collapsed on open; {@code inner} is the task it dispatched, below it. */
    private record NestedAsyncTrace(String traceId, String rootSpanId, String outer, String inner) {}

    private NestedAsyncTrace nestedAsyncTrace() {
        String traceId = traceIdOf(page.navigate(baseUrl + contextPath() + "/orders/enrich?notify=true"));
        JsonNode root = awaitTrace(traceId, BOTH_ASYNC_TASKS).path("data").path("rootSpan");
        List<JsonNode> tasks = new ArrayList<>();
        collectTasks(root, tasks);
        return new NestedAsyncTrace(
                traceId,
                root.path("spanId").asString(),
                tasks.getFirst().path("spanId").asString(),
                tasks.getLast().path("spanId").asString());
    }

    /** Depth first, so a task comes before the tasks dispatched inside it. */
    private static void collectTasks(JsonNode span, List<JsonNode> into) {
        if (AsyncTaskMarker.CONTEXTUAL_NAME.equals(span.path("name").asString())) {
            into.add(span);
        }
        span.path("children").forEach(child -> collectTasks(child, into));
    }

    private String firstRenderedRowSpanId() {
        return (String) overlay.evaluate("root => root.querySelector('#pk-gantt-rows .pk-gantt-row').dataset.spanId");
    }

    private boolean anythingFlashed() {
        return (boolean) overlay.evaluate("root => root.querySelector('.pk-jump-flash') !== null");
    }

    @Test
    void aSpanLinkLandsOnANestedSpanInsideACollapsedSubtree() {
        NestedAsyncTrace fixture = nestedAsyncTrace();

        openTraceDeepLink(fixture.traceId(), "/spans?span=" + fixture.inner());

        assertThat(awaitJumpLanding())
                .containsEntry("flashed", fixture.inner())
                .containsEntry("focused", fixture.inner())
                .containsEntry("visible", true);
        assertThat(page.url()).contains("span=" + fixture.inner());
    }

    @Test
    void aSpanLinkCombinesWithRoot() {
        NestedAsyncTrace fixture = nestedAsyncTrace();

        openTraceDeepLink(fixture.traceId(), "/spans?root=" + fixture.outer() + "&span=" + fixture.inner());

        assertThat(awaitJumpLanding()).containsEntry("flashed", fixture.inner()).containsEntry("visible", true);
        assertThat(firstRenderedRowSpanId()).isEqualTo(fixture.outer());
    }

    @Test
    void aSpanOutsideTheRootSubtreeIsIgnored() {
        NestedAsyncTrace fixture = nestedAsyncTrace();

        openTraceDeepLink(fixture.traceId(), "/spans?root=" + fixture.outer() + "&span=" + fixture.rootSpanId());
        overlay.waitFor("#pk-gantt-rows .pk-gantt-row");

        assertThat(anythingFlashed()).isFalse();
        assertThat(firstRenderedRowSpanId()).isEqualTo(fixture.outer());
    }

    @Test
    void anUnknownSpanOpensTheTraceAsWithoutIt() {
        NestedAsyncTrace fixture = nestedAsyncTrace();

        openTraceDeepLink(fixture.traceId(), "/spans?span=ffffffffffffffff");
        overlay.waitFor("#pk-gantt-rows .pk-gantt-row");

        assertThat(anythingFlashed()).isFalse();
        assertThat(overlay.selectedTab()).isEqualTo("spans");
        assertThat(overlay.evaluate("root => root.querySelectorAll('#pk-gantt-rows .pk-gantt-row').length > 1"))
                .isEqualTo(true);
    }

    @Test
    void aMalformedSpanNeverReachesASelector() {
        NestedAsyncTrace fixture = nestedAsyncTrace();
        List<String> pageErrors = new ArrayList<>();
        page.onPageError(pageErrors::add);

        openTraceDeepLink(fixture.traceId(), "/spans?span=a%22%5D%2C*");
        overlay.waitFor("#pk-gantt-rows .pk-gantt-row");

        assertThat(anythingFlashed()).isFalse();
        assertThat(pageErrors).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void onTheLogsTabSpanKeepsFilteringTheLogs() {
        String traceId = openPageThatLogsAnError();
        JsonNode trace = awaitTrace(traceId, ERROR_LOGGED);
        String errorSpanId = null;
        for (JsonNode log : trace.path("data").path("logs")) {
            if ("ERROR".equals(log.path("level").asString())) {
                errorSpanId = log.path("spanId").asString();
            }
        }

        openTraceDeepLink(traceId, "/logs?span=" + errorSpanId);
        overlay.waitFor(".pk-log");

        assertThat(overlay.selectedTab()).isEqualTo("logs");
        assertThat((List<String>) overlay.evaluate("""
                root => [...new Set([...root.querySelectorAll('.pk-log:not(.pk-log--hidden) .pk-log__span')]
                    .map(button => button.dataset.spanId))]
                """)).containsExactly(errorSpanId);
        assertThat(anythingFlashed()).isFalse();
    }
}
