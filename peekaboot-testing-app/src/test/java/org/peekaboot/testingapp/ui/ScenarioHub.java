package org.peekaboot.testingapp.ui;

import com.microsoft.playwright.Page;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** How the browser tests read the hub's scenario cards. */
final class ScenarioHub {

    static final String CARDS = "#scenario-hub .scenario";

    /**
     * A page.evaluate function describing every card as "id -> METHOD path[ body]" or
     * "id -> latest type operation", with "page href" appended after " | " when it opens a page.
     */
    private static final String DESCRIBE_CARDS = """
            () => [...document.querySelectorAll('%s')].map(card => {
                const data = name => card.getAttribute('data-' + name);
                const link = card.querySelector('.scenario__page');
                const parts = [];
                if (data('method')) {
                    parts.push([data('method'), data('path'), data('body')].filter(Boolean).join(' '));
                } else if (data('latest-type')) {
                    parts.push('latest ' + data('latest-type') + ' ' + data('latest-operation'));
                }
                if (link) {
                    parts.push('page ' + link.getAttribute('href'));
                }
                return data('scenario') + ' -> ' + parts.join(' | ');
            })
            """.formatted(CARDS);

    private ScenarioHub() {}

    /** Every card on the hub {@code page} shows, in order, as {@link #DESCRIBE_CARDS} spells it. */
    @SuppressWarnings("unchecked")
    static List<String> describeCards(Page page) {
        return (List<String>) page.evaluate(DESCRIBE_CARDS);
    }

    static String card(String id) {
        return "#scenario-" + id;
    }

    /** Clicks the card's Run button. */
    static void run(Page page, String id) {
        page.click(card(id) + " .scenario__run");
    }

    /** Waits until the card shows its Open trace link and returns the link's href attribute. */
    static String awaitLink(Page page, String id) {
        return page.waitForSelector(card(id) + " .scenario__trace:not([hidden])")
                .getAttribute("href");
    }

    /** Waits until the card's outcome starts with {@code prefix} and returns the whole text. */
    static String awaitOutcome(Page page, String id, String prefix) {
        page.waitForFunction(
                "([selector, prefix]) => document.querySelector(selector).textContent.startsWith(prefix)",
                List.of(card(id) + " .scenario__outcome", prefix));
        return page.textContent(card(id) + " .scenario__outcome");
    }

    /** The trace a dashboard link names: what sits between {@code #traces/} and the next slash. */
    static String traceIdOf(String href) {
        String afterMarker = href.substring(href.indexOf("#traces/") + "#traces/".length());
        return afterMarker.substring(0, afterMarker.indexOf('/'));
    }

    /** The span the trace's first issue of {@code issueType} points at. */
    static String firstIssueSpan(JsonNode trace, String issueType) {
        for (JsonNode issue : trace.path("summary").path("issues")) {
            if (issueType.equals(issue.path("type").asString())) {
                return issue.path("spanId").asString();
            }
        }
        throw new AssertionError("no " + issueType + " issue on " + trace.path("summary"));
    }
}
