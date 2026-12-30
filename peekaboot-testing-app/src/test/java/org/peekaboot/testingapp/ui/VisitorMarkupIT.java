package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.FormData;
import com.microsoft.playwright.options.RequestOptions;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.fixtures.VisitorMarkupController;
import org.peekaboot.testingapp.integration.ServerTiming;

/**
 * Markup a visitor sends reaches every surface as text. On a public deployment the path, the
 * query, headers, form values, SQL, log lines, exceptions and span tags are written by anyone,
 * and the dashboard, the bar, the error page and the testing app's own pages show them to
 * everyone. Each test sends the
 * payload one way, opens the view that shows it, and asserts that nothing on the page became
 * the element the payload spells and that the payload reads as its own characters.
 *
 * <p>The element check carries the proof. The dashboard's Content-Security-Policy refuses the
 * payload's inline handler, so the {@code window.__pkInjected} flag alone would stay unset on a
 * dashboard that parsed the payload as markup.
 */
class VisitorMarkupIT extends SeededPersonTestBase {

    private static final boolean PLAIN = "plain".equals(System.getProperty("peekaboot.it.jdbc-mode"));

    private static final String PAYLOAD = "<img src=x onerror=\"window.__pkInjected=1\">";

    /** {@link #PAYLOAD} as a browser writes it into a path: the URL standard's path percent-encode set. */
    private static final String PAYLOAD_IN_A_PATH = "%3Cimg%20src=x%20onerror=%22window.__pkInjected=1%22%3E";

    /** No handler answers here, so the request ends on the error page. */
    private static final String MISSING_PATH_PREFIX = VisitorMarkupController.PAGE_PATH + "/missing/";

    /** What {@link #PAYLOAD} becomes on a surface that parses it. */
    private static final String INJECTED_ELEMENT = "img[src='x']";

    private static final String WITH_HTTP_EXCHANGE =
            "trace => (" + ROOT_SPAN_EXPORTED + ")(trace) && trace.data.httpExchange";

    private static final String OVERLAY_TAB_CONTENT = TraceOverlay.HOST + " #pk-tab-content";

    /**
     * A browser percent-encodes the payload's markup characters in a path, Tomcat refuses them
     * unencoded, and Peekaboot keeps the path as it arrived. Every surface therefore shows the
     * encoded form, which spells no element: what this guards is that no surface decodes it.
     */
    @Test
    void aRequestPathRendersAsText() {
        String traceId = traceIdOf(page.navigate(baseUrl + VisitorMarkupController.PATH_PREFIX + PAYLOAD));
        awaitTrace(traceId, WITH_HTTP_EXCHANGE);
        String path = VisitorMarkupController.PATH_PREFIX + PAYLOAD_IN_A_PATH;

        toolbar.awaitStatus();
        assertShownAsText(page.locator("#peekaboot-toolbar-host #pk-path"), path);

        openTraceDeepLink(traceId, "/request");
        assertShownAsText(page.locator(TraceOverlay.HOST + " .pk-overlay__title-path"), path);
        assertShownAsText(requestSection("Request"), path);

        page.navigate(baseUrl + MISSING_PATH_PREFIX + PAYLOAD);
        assertShownAsText(page.locator(".pk-error__path"), MISSING_PATH_PREFIX + PAYLOAD_IN_A_PATH);
    }

    @Test
    void aQueryRendersAsText() {
        String traceId = send(page.request()
                .get(
                        baseUrl + VisitorMarkupController.PAGE_PATH,
                        RequestOptions.create().setQueryParam(VisitorMarkupController.NOTE, PAYLOAD)));
        awaitTrace(traceId, WITH_HTTP_EXCHANGE);

        openTraceDeepLink(traceId, "/request");

        assertShownAsText(requestSection("Query Parameters"), PAYLOAD);
    }

    @Test
    void aHeaderRendersAsText() {
        String traceId = send(page.request()
                .get(
                        baseUrl + VisitorMarkupController.PAGE_PATH,
                        RequestOptions.create().setHeader(VisitorMarkupController.NOTE_HEADER, PAYLOAD)));
        awaitTrace(traceId, WITH_HTTP_EXCHANGE);

        openTraceDeepLink(traceId, "/request");

        assertShownAsText(requestSection("Request Headers"), PAYLOAD);
    }

    /**
     * Submitted through the person edit form, the one a visitor can fill in, so the value is also
     * stored and shown on the testing app's own pages.
     */
    @Test
    void aFormValueRendersAsText() {
        String personPath = "/persons/" + person.getId();
        // Not followed: the trace id that counts is the submission's, not the page it redirects to.
        APIResponse save = page.request()
                .post(
                        baseUrl + personPath,
                        RequestOptions.create()
                                .setMaxRedirects(0)
                                .setForm(FormData.create()
                                        .set("_method", "put")
                                        .set("firstName", PAYLOAD)
                                        .set("lastName", person.getLastName())
                                        .set("email", person.getEmail())));
        assertThat(save.status()).isEqualTo(302);
        String traceId = send(save);
        awaitTrace(traceId, WITH_HTTP_EXCHANGE);

        openTraceDeepLink(traceId, "/request");
        assertShownAsText(requestSection("Form Parameters"), PAYLOAD);

        page.navigate(baseUrl + personPath);
        assertShownAsText(page.locator("#person-first-name"), PAYLOAD);
        page.navigate(baseUrl + "/persons");
        assertShownAsText(page.locator("tr[data-person-id='" + person.getId() + "']"), PAYLOAD);
    }

    /**
     * The payload is in its bind parameters, and in the statement as a quoted literal. Plain JDBC mode masks
     * the literal to {@code ?} before the span is recorded, so there the statement carries no payload to render.
     */
    @Test
    void aSqlBindRendersAsText() {
        String traceId = sendNote(VisitorMarkupController.SQL_PATH);
        awaitTrace(traceId, "trace => (" + ROOT_SPAN_EXPORTED + ")(trace) && (trace.data.queries || []).length > 0");

        openTraceDeepLink(traceId, "/queries");

        assertShownAsText(page.locator(OVERLAY_TAB_CONTENT + " .pk-sql__param-list"), PAYLOAD);
        assertShownAsText(page.locator(OVERLAY_TAB_CONTENT + " .pk-sql__code"), PLAIN ? "first_name = ?" : PAYLOAD);
    }

    /** The line names the payload in its message and in the exception it carries. */
    @Test
    void aLogMessageRendersAsText() {
        String traceId = sendNote(VisitorMarkupController.LOG_PATH);
        awaitTrace(
                traceId,
                "trace => (" + ROOT_SPAN_EXPORTED + ")(trace)"
                        + " && (trace.data.logs || []).some(log => log.message.startsWith('visitor note'))");

        openTraceDeepLink(traceId, "/logs");

        assertShownAsText(page.locator(OVERLAY_TAB_CONTENT + " .pk-log__message"), PAYLOAD);
        assertShownAsText(page.locator(OVERLAY_TAB_CONTENT + " .pk-stack-trace-block"), PAYLOAD);
    }

    /** The failure is named in the overlay's header and on its span, in the message and in the stack trace. */
    @Test
    void anExceptionMessageRendersAsText() {
        String traceId = sendNote(VisitorMarkupController.FAILED_SPAN_PATH);
        awaitTrace(traceId, "trace => (" + ROOT_SPAN_EXPORTED + ")(trace) && trace.summary.cause?.type");

        openTraceDeepLink(traceId, "/spans");
        overlay.click(".pk-gantt-all-details");

        assertShownAsText(page.locator(TraceOverlay.HOST + " .pk-overlay__cause-text"), PAYLOAD);
        assertShownAsText(page.locator(OVERLAY_TAB_CONTENT + " .pk-span-details__error-message"), PAYLOAD);
        assertShownAsText(
                page.locator(OVERLAY_TAB_CONTENT + " .pk-span-details__exception .pk-stack-trace-block"), PAYLOAD);
    }

    /** The span carries the payload in its name as well as its tag. */
    @Test
    void aSpanTagRendersAsText() {
        String traceId = sendNote(VisitorMarkupController.SPAN_PATH);
        awaitTrace(
                traceId,
                "trace => (" + ROOT_SPAN_EXPORTED + ")(trace) && (function named(span) {"
                        + " return span.name.startsWith('visitor ') || (span.children || []).some(named);"
                        + " })(trace.data.rootSpan)");

        openTraceDeepLink(traceId, "/spans");
        overlay.click(".pk-gantt-all-details");

        assertShownAsText(page.locator(OVERLAY_TAB_CONTENT + " .pk-span-tags__value"), PAYLOAD);
        assertShownAsText(page.locator(OVERLAY_TAB_CONTENT + " .pk-gantt-name__text"), PAYLOAD);
    }

    /** In the message and in the stack trace's first line; {@link #aRequestPathRendersAsText} covers its path. */
    @Test
    void theErrorPageShowsTheMessageAsText() {
        page.navigate(
                baseUrl + VisitorMarkupController.EXCEPTION_PATH + "?" + VisitorMarkupController.NOTE + "=" + PAYLOAD);
        page.waitForSelector(".pk-error");

        assertShownAsText(page.locator(".pk-error__message"), PAYLOAD);
        assertShownAsText(page.locator(".pk-error__frames"), PAYLOAD);
    }

    /**
     * The edit form's redirect names its trace in {@code via}, and the landing page links that
     * trace. Anyone can write the parameter, so a value that is no trace id is dropped.
     */
    @Test
    void aViaParameterNeverBecomesMarkup() {
        page.navigate(baseUrl + "/persons?via=" + URLEncoder.encode(PAYLOAD, StandardCharsets.UTF_8));

        // The via link is settled before the page's own trace is awaited, so a shown trace link proves it ran.
        page.waitForSelector("#banner-trace:not([hidden])");

        assertNothingInjected();
        assertThat(page.locator("#banner-via").isHidden()).isTrue();
    }

    /** One of the overlay's Request tab sections, by its heading. */
    private Locator requestSection(String heading) {
        return page.locator(OVERLAY_TAB_CONTENT + " .pk-request-section")
                .filter(new Locator.FilterOptions()
                        .setHas(page.getByText(heading, new Page.GetByTextOptions().setExact(true))));
    }

    private String sendNote(String path) {
        return send(page.request()
                .get(baseUrl + path, RequestOptions.create().setQueryParam(VisitorMarkupController.NOTE, PAYLOAD)));
    }

    private static String send(APIResponse response) {
        return ServerTiming.traceId(response.headers().get("server-timing"));
    }

    /**
     * {@code scope} shows {@code text} as its own characters, and no element the payload spells
     * exists anywhere on the page, the bar's and the overlay's shadow roots included. Surfaces that
     * render together are checked together, so a parsed element is named by the class of its parent.
     */
    private void assertShownAsText(Locator scope, String text) {
        scope.first().waitFor();

        assertNothingInjected();
        assertThat(scope.filter(new Locator.FilterOptions().setHasText(text))
                        .first()
                        .isVisible())
                .as("%s shows %s as text, not %s", scope, text, scope.allTextContents())
                .isTrue();
    }

    private void assertNothingInjected() {
        assertThat((List<?>) page.locator(INJECTED_ELEMENT)
                        .evaluateAll("elements => elements.map(element => element.parentElement.className"
                                + " || element.parentElement.tagName)"))
                .as("parents of elements parsed out of the payload")
                .isEmpty();
        assertThat(page.evaluate("() => window.__pkInjected")).isNull();
    }
}
