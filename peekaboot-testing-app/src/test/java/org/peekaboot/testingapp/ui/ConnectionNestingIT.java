package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.testingapp.integration.SpanTree;
import tools.jackson.databind.JsonNode;

/**
 * A real request's statement in the trace API and the Spans tab. Both JDBC modes record it beside the connection it
 * ran on, and both show it under that connection; the plain-jdbc run repeats this class.
 */
class ConnectionNestingIT extends TraceOverlayTestBase {

    @Test
    void aStatementRecordedBesideItsConnectionIsServedAndDrawnUnderIt() {
        openPersonsPage();
        String traceId = toolbar.traceId();
        JsonNode trace = awaitTrace(traceId, ROOT_SPAN_EXPORTED);
        String queryId =
                trace.path("data").path("queries").get(0).path("spanId").asString();

        String servedParentId =
                SpanTree.parentOfSpan(trace, queryId).path("spanId").asString();
        SpanData connection = storedSpan(traceId, servedParentId);
        assertThat(connection.name())
                .as("the query's parent in the served tree")
                .isEqualTo("connection");
        // Breaks on datasource-micrometer 1.5.2/2.3.2, which records the connection as the parent.
        // https://github.com/jdbc-observations/datasource-micrometer/pull/134
        assertThat(storedSpan(traceId, queryId).parentId())
                .as("recorded beside the connection, under the span that took it")
                .isEqualTo(connection.parentId());

        toolbar.openOverlay();
        String queryRow = ".pk-gantt-row[data-span-id='" + queryId + "']";
        overlay.waitFor(queryRow);
        assertThat(drawnPlace(queryId))
                .isEqualTo(Map.of("owner", servedParentId, "depthBelowOwner", 1, "visible", true));

        overlay.click(".pk-gantt-row[data-span-id='" + servedParentId + "'] .pk-gantt-toggle");
        assertThat(drawnPlace(queryId)).containsEntry("visible", false);

        overlay.openTab("queries");
        String queryLink = ".pk-query-item .pk-span-tree-link[data-span-id='" + queryId + "']";
        overlay.waitFor(queryLink);
        overlay.click(queryLink);
        assertThat(awaitJumpLanding()).containsEntry("flashed", queryId).containsEntry("visible", true);
    }

    /** The span whose row the query's row is drawn under, how many levels below it, and whether it shows. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> drawnPlace(String spanId) {
        return (Map<String, Object>) overlay.evaluate("""
                (root, spanId) => {
                    const entry = root.querySelector(`.pk-gantt-row[data-span-id="${spanId}"]`).closest('.pk-gantt-span');
                    const depth = Number(entry.dataset.depth);
                    let owner = entry.previousElementSibling;
                    while (owner && Number(owner.dataset.depth) >= depth) owner = owner.previousElementSibling;
                    return {
                        owner: owner.querySelector('.pk-gantt-row').dataset.spanId,
                        depthBelowOwner: depth - Number(owner.dataset.depth),
                        visible: entry.checkVisibility()
                    };
                }
                """, spanId);
    }

    private SpanData storedSpan(String traceId, String spanId) {
        List<SpanData> spans =
                traceStore.getTrace(traceId).orElseThrow().snapshot().spans();
        return spans.stream()
                .filter(span -> span.spanId().equals(spanId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no stored span " + spanId + " among " + spans));
    }
}
