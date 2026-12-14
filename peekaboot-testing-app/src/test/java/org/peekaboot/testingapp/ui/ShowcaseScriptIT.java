package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Route;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The hub's page script, its pure functions called straight through the {@code showcase} its script element carries. */
class ShowcaseScriptIT extends PlaywrightTestBase {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-b7ad6b7169203331-01";

    private static final String ROOT = "0".repeat(16);
    private static final String CAUSE = "c".repeat(16);
    private static final String SLOW_QUERY = "d".repeat(16);
    private static final String HOTSPOT = "e".repeat(16);
    private static final String CONSUMER = "1".repeat(16);
    private static final String TAGGED = "2".repeat(16);
    private static final String NAMED = "3".repeat(16);
    private static final String OUTER_ASYNC = "4".repeat(16);
    private static final String INNER_ASYNC = "5".repeat(16);

    private final List<String> pageErrors = new CopyOnWriteArrayList<>();

    @BeforeEach
    void openHub() {
        page.onPageError(pageErrors::add);
        page.navigate(baseUrl + "/");
        // The page itself adds nothing to window (ToolbarIT), so the test puts the functions there for its own calls.
        page.evaluate("() => { window.showcase = document.getElementById('showcase-script').showcase; }");
    }

    @Test
    void readsTheTraceIdOutOfAServerTimingValue() {
        assertThat(serverTimingId("trace;desc=\"" + TRACEPARENT + "\"")).isEqualTo(TRACE_ID);
        assertThat(serverTimingId("db;dur=53, trace;desc=\"" + TRACEPARENT + "\""))
                .isEqualTo(TRACE_ID);
        assertThat(serverTimingId("trace;desc=\"00-xyz\"")).isNull();
        assertThat(serverTimingId("")).isNull();
        assertThat(serverTimingId(null)).isNull();
    }

    @Test
    void readsTheTraceIdOutOfATraceparent() {
        assertThat(evaluate("v => showcase.traceIdFromTraceparent(v)", TRACEPARENT))
                .isEqualTo(TRACE_ID);
        assertThat(evaluate("v => showcase.traceIdFromTraceparent(v)", "00-xyz"))
                .isNull();
        assertThat(evaluate("v => showcase.traceIdFromTraceparent(v)", null)).isNull();
    }

    @Test
    void readsThePagesOwnTraceIdOutOfNavigationTiming() {
        String own = toolbar.traceId();

        assertThat(evaluate("() => showcase.traceIdFromNavigation()", null)).isEqualTo(own);
    }

    @Test
    void focusRulesTryPeekaboosVerdictsInOrder() {
        assertThat(focus(true, "cause")).isEqualTo(CAUSE);
        assertThat(focus(true, "hotspot")).isEqualTo(HOTSPOT);
        assertThat(focus(true, "issue:SLOW_QUERY")).isEqualTo(SLOW_QUERY);
        assertThat(focus(true, "kind:CONSUMER")).isEqualTo(CONSUMER);
        assertThat(focus(true, "tag:http.url")).isEqualTo(TAGGED);
        assertThat(focus(true, "name:order.")).isEqualTo(NAMED);
        assertThat(focus(true, "async")).isEqualTo(INNER_ASYNC);
        assertThat(focus(true, "issue:REPEATED_QUERY|cause")).isEqualTo(CAUSE);
        assertThat(focus(true, "issue:REPEATED_QUERY")).isNull();
        assertThat(focus(true, "")).isNull();
        assertThat(focus(true, "bogus:x")).isNull();
    }

    @Test
    void aTraceWithoutACauseFallsThroughToTheNextRule() {
        assertThat(focus(false, "cause")).isNull();
        assertThat(focus(false, "cause|async")).isEqualTo(INNER_ASYNC);
    }

    @Test
    void focusRulesReadTheOrphansOfATraceWhoseRootHasNotArrived() {
        Object spanId = page.evaluate(
                "([json, rules]) => { const trace = JSON.parse(json); trace.data.orphans = [trace.data.rootSpan]; trace.data.rootSpan = null;"
                        + " return showcase.focusSpanId(trace, rules); }",
                Arrays.asList(trace(true, true), "async"));

        assertThat(spanId).isEqualTo(INNER_ASYNC);
    }

    @Test
    void linksTheFocusSpanOrTheTab() {
        String dashboard = "/peekaboot/ui/dashboard/index.html";

        assertThat(traceLink(dashboard, TRACE_ID, CAUSE, "logs"))
                .isEqualTo(dashboard + "#traces/" + TRACE_ID + "/spans?span=" + CAUSE);
        assertThat(traceLink(dashboard, TRACE_ID, null, "logs")).isEqualTo(dashboard + "#traces/" + TRACE_ID + "/logs");
        assertThat(traceLink(dashboard, TRACE_ID, "not-a-span", "logs"))
                .isEqualTo(dashboard + "#traces/" + TRACE_ID + "/logs");
        assertThat(traceLink(dashboard, "not-a-trace", CAUSE, "logs")).isNull();
    }

    @Test
    void awaitTraceGivesUpOnATraceThatNeverArrives() {
        Object result = page.evaluate(
                "([api, traceId]) => showcase.awaitTrace(api, traceId, 'cause', {timeoutMs: 600, intervalMs: 100})",
                Arrays.asList(apiBase(), "f".repeat(32)));

        assertThat(result).isNull();
        assertThat(pageErrors).isEmpty();
    }

    /** The root arrives first and is complete; the async span lands a poll or two later. */
    @Test
    void awaitTraceKeepsPollingPastCompleteUntilTheFocusSpanArrives() {
        String traceId = "a".repeat(32);
        AtomicInteger polls = new AtomicInteger();
        page.route(
                "**/peekaboot/api/traces/" + traceId,
                route -> route.fulfill(new Route.FulfillOptions()
                        .setContentType("application/json")
                        .setBody(servedTrace(polls.incrementAndGet() >= 3))));

        Object spanId = page.evaluate(
                "async ([api, traceId]) => showcase.focusSpanId("
                        + "await showcase.awaitTrace(api, traceId, 'async', {timeoutMs: 5000, intervalMs: 50}), 'async')",
                Arrays.asList(apiBase(), traceId));

        assertThat(spanId).isEqualTo(INNER_ASYNC);
        assertThat(polls.get()).isEqualTo(3);
    }

    /** Place order's consumer lands after its order.placed span, which a later rule would settle for. */
    @Test
    void awaitTraceWaitsForTheFirstRuleWhileALaterOneAlreadyFindsASpan() {
        String traceId = "c".repeat(32);
        AtomicInteger polls = new AtomicInteger();
        page.route(
                "**/peekaboot/api/traces/" + traceId,
                route -> route.fulfill(new Route.FulfillOptions()
                        .setContentType("application/json")
                        .setBody(servedTrace(polls.incrementAndGet() >= 3))));

        Object spanId = page.evaluate(
                "async ([api, traceId, rules]) => showcase.focusSpanId("
                        + "await showcase.awaitTrace(api, traceId, rules, {timeoutMs: 5000, intervalMs: 50}), rules)",
                Arrays.asList(apiBase(), traceId, "async|name:order."));

        assertThat(spanId).isEqualTo(INNER_ASYNC);
        assertThat(polls.get()).isEqualTo(3);
    }

    @Test
    void awaitTraceSettlesForALaterRuleOnceTimeIsUp() {
        String traceId = "d".repeat(32);
        page.route(
                "**/peekaboot/api/traces/" + traceId,
                route -> route.fulfill(new Route.FulfillOptions()
                        .setContentType("application/json")
                        .setBody(servedTrace(false))));

        Object spanId = page.evaluate(
                "async ([api, traceId, rules]) => showcase.focusSpanId("
                        + "await showcase.awaitTrace(api, traceId, rules, {timeoutMs: 600, intervalMs: 100}), rules)",
                Arrays.asList(apiBase(), traceId, "async|name:order."));

        assertThat(spanId).isEqualTo(NAMED);
    }

    @Test
    void awaitTraceStopsAtCompleteWhenTheTraceHasNoFocusRule() {
        String traceId = "b".repeat(32);
        AtomicInteger polls = new AtomicInteger();
        page.route("**/peekaboot/api/traces/" + traceId, route -> {
            polls.incrementAndGet();
            route.fulfill(new Route.FulfillOptions()
                    .setContentType("application/json")
                    .setBody(servedTrace(false)));
        });

        page.evaluate(
                "([api, traceId]) => showcase.awaitTrace(api, traceId, '', {timeoutMs: 5000, intervalMs: 50})",
                Arrays.asList(apiBase(), traceId));

        assertThat(polls.get()).isEqualTo(1);
    }

    private Object serverTimingId(String value) {
        return evaluate("v => showcase.traceIdFromServerTiming(v)", value);
    }

    private Object traceLink(String dashboard, String traceId, String spanId, String tab) {
        return page.evaluate(
                "([d, t, s, tab]) => showcase.traceLink(d, t, s, tab)", Arrays.asList(dashboard, traceId, spanId, tab));
    }

    private Object focus(boolean withCause, String rules) {
        return page.evaluate(
                "([json, rules]) => showcase.focusSpanId(JSON.parse(json), rules)",
                Arrays.asList(trace(withCause, true), rules));
    }

    private Object evaluate(String function, Object arg) {
        return page.evaluate(function, arg);
    }

    private String apiBase() {
        return (String) page.evaluate("() => document.getElementById('scenario-hub').dataset.api");
    }

    private static String servedTrace(boolean withAsyncSpans) {
        return trace(true, withAsyncSpans);
    }

    /** A complete trace whose tree holds one span for each focus rule, the async ones nested. */
    private static String trace(boolean withCause, boolean withAsyncSpans) {
        String async = withAsyncSpans
                ? ",{\"spanId\":\"%s\",\"name\":\"async\",\"kind\":\"INTERNAL\",\"tags\":{},\"asyncEntry\":true,\"children\":["
                                .formatted(OUTER_ASYNC)
                        + "{\"spanId\":\"%s\",\"name\":\"async\",\"kind\":\"INTERNAL\",\"tags\":{},\"asyncEntry\":true,\"children\":[]}]}"
                                .formatted(INNER_ASYNC)
                : "";
        return """
                {"summary":{"traceId":"%s","complete":true,
                  "cause":%s,
                  "hotspots":[{"spanId":"%s"}],
                  "issues":[{"type":"SLOW_QUERY","spanId":"%s"}]},
                 "data":{"orphans":[],"rootSpan":{"spanId":"%s","name":"GET /x","kind":"SERVER","tags":{},"asyncEntry":false,
                  "children":[
                   {"spanId":"%s","name":"consume","kind":"CONSUMER","tags":{},"asyncEntry":false,"children":[]},
                   {"spanId":"%s","name":"GET","kind":"CLIENT","tags":{"http.url":"http://x"},"asyncEntry":false,"children":[]},
                   {"spanId":"%s","name":"order.placed","kind":"INTERNAL","tags":{},"asyncEntry":false,"children":[]}
                   %s]}}}
                """.formatted(
                        TRACE_ID,
                        withCause ? "{\"spanId\":\"" + CAUSE + "\"}" : "null",
                        HOTSPOT,
                        SLOW_QUERY,
                        ROOT,
                        CONSUMER,
                        TAGGED,
                        NAMED,
                        async);
    }
}
