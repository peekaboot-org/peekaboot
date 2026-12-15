package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.Scenario.Focus;
import org.peekaboot.testingapp.showcase.Scenario.Run;
import org.peekaboot.testingapp.showcase.Scenario.TraceSource;
import tools.jackson.databind.json.JsonMapper;

/** Runs one catalogue scenario in the browser and checks that its card keeps what it promises against the trace. */
final class ScenarioWalk {

    /**
     * A JS function of the stored trace, a span id and one focus rule: whether the span satisfies the rule as
     * showcase-script.html resolves it. Judged as membership, because the card resolved its rule on an earlier
     * snapshot and a later span can change which CONSUMER is first or which async entry is deepest. The top
     * hotspot stays the top one: the card links the first and the only hotspot scenario is synchronous.
     */
    private static final String FOCUS_HOLDS = """
            (trace, spanId, rule) => {
                const separator = rule.indexOf(':');
                const name = separator < 0 ? rule : rule.slice(0, separator);
                const argument = separator < 0 ? undefined : rule.slice(separator + 1);
                const spans = [];
                const visit = span => { spans.push(span); (span.children || []).forEach(visit); };
                (trace.data.rootSpan ? [trace.data.rootSpan] : trace.data.orphans || []).forEach(visit);
                const span = spans.find(candidate => candidate.spanId === spanId);
                switch (name) {
                    case 'cause': return trace.summary.cause?.spanId === spanId;
                    case 'hotspot': return trace.summary.hotspots?.[0]?.spanId === spanId;
                    case 'issue': return (trace.summary.issues || []).some(issue => issue.type === argument && issue.spanId === spanId);
                    case 'kind': return span?.kind === argument;
                    case 'tag': return span != null && (span.tags || {})[argument] != null;
                    case 'name': return (span?.name || '').startsWith(argument);
                    case 'async': return span?.asyncEntry === true;
                    default: throw new Error('the walk has no check for focus rule ' + rule);
                }
            }""";

    private static final String SPAN_LINK = "/spans?span=";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PlaywrightTestBase test;

    ScenarioWalk(PlaywrightTestBase test) {
        this.test = test;
    }

    /** URL-encodes {@code value} for a query parameter. */
    static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** Runs the scenario's card on the hub: it answers the declared status and links its own trace at its focus. */
    void assertRunLandsOnItsFocus(Scenario scenario) {
        Run run = scenario.run();
        Page page = test.page;
        page.navigate(test.baseUrl + "/");

        Response answer = page.waitForResponse(
                response -> run.method().equals(response.request().method())
                        && (test.baseUrl + run.path()).equals(response.url()),
                () -> ScenarioHub.run(page, scenario.id()));

        assertThat(answer.status()).as("status of %s", scenario.id()).isEqualTo(run.expectedStatus());
        String traceId = run.traceSource() == TraceSource.RESPONSE_BODY
                ? PlaywrightTestBase.readJson(answer.text()).path("traceId").asString()
                : PlaywrightTestBase.traceIdOf(answer);
        ScenarioHub.awaitOutcome(page, scenario.id(), run.expectedStatus() + ", as expected");
        String href = ScenarioHub.awaitLink(page, scenario.id());
        assertThat(ScenarioHub.traceIdOf(href))
                .as("trace %s links", scenario.id())
                .isEqualTo(traceId);

        assertFocus(scenario, href, traceId);
    }

    /**
     * Checks that {@code href}, a link to {@code traceId}, points at a span satisfying the first alternative of the
     * scenario's focus rules, or at its tab when it has none, and that opening it shows that tab.
     */
    void assertFocus(Scenario scenario, String href, String traceId) {
        Focus focus = scenario.focus();
        String first = focus.rules().split("\\|", -1)[0];
        boolean spanLink = !first.isEmpty();
        if (spanLink) {
            assertThat(href).as("focus link of %s", scenario.id()).contains("#traces/" + traceId + SPAN_LINK);
            String spanId = href.substring(href.indexOf(SPAN_LINK) + SPAN_LINK.length());
            test.awaitTrace(
                    traceId,
                    "trace => (" + FOCUS_HOLDS + ")(trace, " + JSON.writeValueAsString(spanId) + ", "
                            + JSON.writeValueAsString(first) + ")");
        } else {
            assertThat(href).as("focus link of %s", scenario.id()).endsWith("#traces/" + traceId + "/" + focus.tab());
        }

        Page page = test.page;
        page.navigate((String) page.evaluate("href => new URL(href, document.baseURI).href", href));
        test.overlay.awaitTrace(traceId);
        test.overlay.waitFor(".pk-tab[aria-selected=\"true\"]");
        assertThat(test.overlay.selectedTab())
                .as("tab %s opens on", scenario.id())
                .isEqualTo(spanLink ? "spans" : focus.tab());
    }
}
