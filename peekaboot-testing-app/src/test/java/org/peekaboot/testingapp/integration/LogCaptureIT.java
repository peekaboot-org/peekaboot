package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Covers the log-capture path end to end without a browser.
 *
 * <p>{@code PeekabootLogbackAppender} keeps a log only when the logging event carries a
 * {@code traceId} in its MDC, and peekaboot never populates that MDC itself - it relies
 * entirely on Micrometer's OpenTelemetry-to-SLF4J bridge. The toolbar's own trace id comes
 * from a different source ({@code tracer.currentSpan()} in {@code DevToolbarFilter}), so a
 * broken MDC bridge still yields a perfectly populated toolbar whose log counts are all
 * zero. Only an assertion on a captured log distinguishes the two.
 *
 * <p>The browser-driven tests that depend on captured logs
 * ({@code ToolbarIT.toolbarShowsErrorLogCountWhenRequestLogsAnError} and
 * {@code LogsTabIT.logsFilterChipUsesTheContrastTunedForeground}) fail with an
 * opaque Playwright timeout when this breaks. This test fails with the actual count
 * instead, and pins the boundary: green here plus red there means the regression is in the
 * frontend render, not in capture.
 *
 * <p>Waiting for the root span is enough to know the logs are in: spans arrive via the OTel
 * BatchSpanProcessor whereas logs are published synchronously during the request, so a trace
 * whose root span is stored has already received every log it will ever get.
 */
class LogCaptureIT extends TestingAppITBase {

    @Test
    void errorLoggedInsideRequestIsCapturedAgainstThatRequestsTrace() {
        JsonNode trace = traces.awaitTrace(traces.get("/persons?error=true"), TraceApiClient.ROOT_SPAN_EXPORTED);

        assertThat(trace.path("summary")
                        .path("counts")
                        .path("logs")
                        .path("errorCount")
                        .asInt())
                .as(
                        "the ERROR PersonController logs for /persons?error=true must be captured against "
                                + "trace %s; a count of 0 means the log event carried no MDC traceId",
                        trace.path("summary").path("traceId").asString())
                .isEqualTo(1);
    }

    /**
     * The Logs tab can only fold a trace it was given; this pins the boundary end to end,
     * ranges included - not just that some text arrived, but that the range naming
     * {@code PersonController}'s own frame as the application's own points at the right line.
     */
    @Test
    void theCapturedErrorCarriesItsStackTrace() {
        JsonNode trace = traces.awaitTrace(traces.get("/persons?error=true"), TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode withTrace = trace.path("data")
                .path("logs")
                .valueStream()
                .filter(log -> !log.path("stackTrace").isNull())
                .findFirst()
                .orElseThrow(() -> new AssertionError("no captured log carried a stack trace"));
        String[] lines = withTrace.path("stackTrace").asString().split("\n");
        assertThat(lines).anySatisfy(line -> assertThat(line).contains("\tat "));

        JsonNode applicationFrames = withTrace.path("applicationFrames");
        assertThat(applicationFrames.size())
                .as("PersonController.persons sits in the one contiguous run of application frames")
                .isEqualTo(1);
        int start = applicationFrames.get(0).path("start").asInt();
        assertThat(lines[start]).contains("PersonController.persons");
    }

    /** The line names who wrote it: the controller's logger, on the Tomcat thread that served the request. */
    @Test
    void aCapturedLogNamesItsTraceLoggerAndThread() {
        String traceId = traces.get("/persons?error=true");
        JsonNode trace = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED);

        JsonNode log = trace.path("data")
                .path("logs")
                .valueStream()
                .filter(entry -> "ERROR".equals(entry.path("level").asString("")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no ERROR log on trace " + traceId));
        assertThat(log.path("traceId").asString()).isEqualTo(traceId);
        assertThat(log.path("logger").asString()).isEqualTo("org.peekaboot.testingapp.controller.PersonController");
        assertThat(log.path("thread").asString()).matches("http-nio-.+-exec-\\d+");
    }

    /**
     * A request that logs nothing at ERROR must not report an error count - guards the
     * assertion above against passing on any trace that merely happens to hold an error.
     */
    @Test
    void requestWithoutAnErrorLogReportsNoErrorCount() {
        String traceId = traces.get("/persons");

        JsonNode logs = traces.awaitTrace(traceId, TraceApiClient.ROOT_SPAN_EXPORTED)
                .path("summary")
                .path("counts")
                .path("logs");

        assertThat(logs.path("errorCount").asInt())
                .as("/persons logs no ERROR, so trace %s must report none", traceId)
                .isZero();
    }
}
