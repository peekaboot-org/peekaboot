package org.peekaboot.backend.errorpage;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.RequestDispatcher;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The page Peekaboot renders where Boot would render the whitelabel page. It asks the
 * application's own ErrorAttributes for every detail it shows, so the application's
 * spring.web.error.include-* settings are neither read nor changed by it.
 */
class PeekabootErrorViewTest {

    private final PeekabootErrorView view = new PeekabootErrorView(
            new DefaultErrorAttributes(),
            new StackTraceRules(List.of(), List.of("com.example")),
            PeekabootPaths.defaults(),
            new MaskingEngine());

    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        request = new MockHttpServletRequest("GET", "/error");
        request.setServletPath("/error");
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 500);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/boom");
        request.setAttribute(RequestDispatcher.ERROR_METHOD, "GET");
        response = new MockHttpServletResponse();
    }

    @Test
    void namesTheStatusItsReasonAndTheRequestThatFailed() throws Exception {
        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("500")
                .contains("Internal Server Error")
                .contains("GET")
                .contains("/boom");
    }

    /**
     * The status is the shared badge primitive, so the page has to pick a variant. A server
     * error takes the full pill, the same tier every other Peekaboot surface shows a 5xx in.
     */
    @Test
    void fillsTheStatusPillForAServerError() throws Exception {
        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("<p class=\"pk-badge pk-badge--error pk-error__status\">500</p>");
    }

    /** A client error recedes beside a server error, which is what the soft tier is for. */
    @Test
    void softensTheStatusPillForAClientError() throws Exception {
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 404);

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("<p class=\"pk-badge pk-badge--error-soft pk-error__status\">404</p>");
    }

    /**
     * A container that sets no ERROR_METHOD leaves the request line the path alone. What is
     * left where the method would have been is whitespace, which .pk-error__request's flex row
     * does not render as an item - the one reason that rule is flex rather than inline text.
     */
    @Test
    void leavesTheMethodOutOfTheRequestLineWhereTheContainerSetsNone() throws Exception {
        request.removeAttribute(RequestDispatcher.ERROR_METHOD);

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("<p class=\"pk-error__request\"> <span class=\"pk-error__path\">/boom</span></p>")
                .doesNotContain("GET");
    }

    @Test
    void servesUtf8Html() throws Exception {
        view.render(Map.of(), request, response);

        assertThat(response.getContentType()).isEqualTo("text/html;charset=UTF-8");
        assertThat(response.getContentAsString()).startsWith("<!doctype html>").endsWith("</html>");
    }

    /**
     * The exception and its trace are the reason this page exists. Asserted on the rendered
     * frame markup rather than on the class name alone, which the page's own inlined
     * stylesheet spells too.
     */
    @Test
    void carriesTheExceptionAndItsStackTrace() throws Exception {
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("gateway unreachable"));

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("java.lang.IllegalStateException")
                .contains("gateway unreachable")
                .contains("<span class=\"pk-stack-trace__frame");
    }

    /** A sendError carries a message and no exception; the page then has no trace to show. */
    @Test
    void showsTheMessageAloneWhereThereIsNoException() throws Exception {
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 404);
        request.setAttribute(RequestDispatcher.ERROR_MESSAGE, "No handler for /nope");

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("404")
                .contains("No handler for /nope")
                .doesNotContain("<span class=\"pk-stack-trace__frame");
    }

    /** The path is whatever the request carried, and it is written into markup. */
    @Test
    void escapesMarkupInTheRequestPath() throws Exception {
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/<script>alert(1)</script>");

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .doesNotContain("<script>alert(1)")
                .contains("&lt;script&gt;");
    }

    /** A session id rides in the path as a path parameter, so the path is masked like the message. */
    @Test
    void masksASessionIdInTheRequestPath() throws Exception {
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/orders;jsessionid=PK1SESSION42");

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString()).doesNotContain("PK1SESSION42").contains("/orders;jsessionid=******");
    }

    /** One pass fills the page, so a path spelling a placeholder shows as written and fills nothing. */
    @Test
    void showsAPlaceholderLookingPathVerbatim() throws Exception {
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/{{DETAIL}}");

        view.render(Map.of(), request, response);

        String html = response.getContentAsString();
        assertThat(html).contains("<span class=\"pk-error__path\">/{{DETAIL}}</span>");
        assertThat(html).containsOnlyOnce("class=\"pk-error__detail\"");
    }

    @Test
    void leavesNoPlaceholderUnfilled() throws Exception {
        view.render(Map.of(), request, response);
        String messageOnly = response.getContentAsString();

        assertThat(messageOnly).doesNotContain("{{");
        assertThat(render(view(List.of("org.springframework"), true))).doesNotContain("{{");
    }

    @Test
    void showsAMessageWithRegexReplacementCharactersVerbatim() {
        IllegalStateException exception = new IllegalStateException("costs $1 \\ more");
        exception.setStackTrace(
                new StackTraceElement[] {new StackTraceElement("com.example.Widget", "process", "Widget.java", 10)});

        assertThat(render(view(List.of(), false), exception))
                .contains("<p class=\"pk-error__message\">costs $1 \\ more</p>");
    }

    /** The message on the no-exception branch is exactly as attacker-controllable as the path. */
    @Test
    void escapesMarkupInTheMessageWhereThereIsNoException() throws Exception {
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 404);
        request.setAttribute(RequestDispatcher.ERROR_MESSAGE, "<script>alert(1)</script>");

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .doesNotContain("<script>alert(1)")
                .contains("&lt;script&gt;");
    }

    /** A driver puts its connection URL in the message, and the trace's first line repeats the message. */
    @Test
    void masksACredentialInTheExceptionMessage() throws Exception {
        request.setAttribute(
                RequestDispatcher.ERROR_EXCEPTION,
                new IllegalStateException("cannot reach jdbc:postgresql://app:S3cr3tPassw0rd@db:5432/orders"));

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("<p class=\"pk-error__message\">cannot reach jdbc:postgresql://******@db:5432/orders</p>")
                .contains("IllegalStateException: cannot reach jdbc:postgresql://******@db:5432/orders")
                .doesNotContain("S3cr3tPassw0rd");
    }

    /** A cause's message is on the page only as a line of the trace. */
    @Test
    void masksACredentialInACausesMessageInTheStackTrace() throws Exception {
        request.setAttribute(
                RequestDispatcher.ERROR_EXCEPTION,
                new IllegalStateException(
                        "startup failed", new RuntimeException("GET https://api.example.com/v1?api_key=abc123")));

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString()).contains("?api_key=******").doesNotContain("abc123");
    }

    @Test
    void masksACredentialInASendErrorMessage() throws Exception {
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 404);
        request.setAttribute(RequestDispatcher.ERROR_MESSAGE, "bad link https://admin:hunter2@internal.example.com/x");

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("https://******@internal.example.com/x")
                .doesNotContain("hunter2");
    }

    /** The quoted-option rule reads a double quote, which escaping would have turned into an entity. */
    @Test
    void masksAQuotedCredentialBeforeEscapingIt() throws Exception {
        request.setAttribute(
                RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("login failed for password=\"hunter2\""));

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("<p class=\"pk-error__message\">login failed for password=&quot;******&quot;</p>")
                .contains("IllegalStateException: login failed for password=&quot;******&quot;")
                .doesNotContain("hunter2");
    }

    /**
     * The trace is masked whole and folded afterwards. A key that spans lines matches only that
     * way, and it leaves fewer lines behind, which the folding has to count.
     */
    @Test
    void masksAKeyThatSpansLinesOfTheStackTraceBeforeFoldingIt() {
        String page = render(
                view(List.of("org.springframework"), true),
                exceptionWithFrameworkFrames("bad key -----BEGIN PRIVATE KEY-----\nMIIEvQ\n-----END PRIVATE KEY-----"));

        assertThat(page)
                .contains("IllegalStateException: bad key ******\n</span>"
                        + "<span class=\"pk-stack-trace__frame pk-stack-trace__frame--app\">"
                        + "\tat com.example.Widget.process(Widget.java:10)\n</span>"
                        + "<details class=\"pk-stack-trace__hidden\">")
                .contains("2 frames hidden")
                .doesNotContain("MIIEvQ", "PRIVATE KEY");
    }

    /** Behind a context path every URL the page writes has to carry that prefix, like the bar's. */
    @Test
    void prefixesItsStylesheetsWithTheContextPath() throws Exception {
        request.setContextPath("/app");

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString()).contains("href=\"/app/peekaboot/ui/assets/tokens.css\"");
    }

    /** The context path is the one request-derived value in its URLs, so it is escaped like every other. */
    @Test
    void escapesMarkupInTheContextPath() throws Exception {
        request.setContextPath("/a\"b<c>");

        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("href=\"/a&quot;b&lt;c&gt;/peekaboot/ui/assets/tokens.css\"")
                .doesNotContain("/a\"b<c>");
    }

    /** spring.mvc.servlet.path moves the dashboard, and with it every URL the page writes. */
    @Test
    void prefixesItsUrlsWithTheDispatcherServletsPrefix() throws Exception {
        PeekabootErrorView underApp = new PeekabootErrorView(
                new DefaultErrorAttributes(),
                new StackTraceRules(List.of(), List.of("com.example")),
                new PeekabootPaths("/actuator", "", "/app"),
                new MaskingEngine());

        underApp.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("href=\"/app/peekaboot/ui/assets/tokens.css\"")
                .contains("href=\"/app/peekaboot/\"");
    }

    /** The page is Peekaboot's, not the application's: it says so and names the way out. */
    @Test
    void saysWhereThePageCameFromAndHowToTurnItOff() throws Exception {
        view.render(Map.of(), request, response);

        assertThat(response.getContentAsString())
                .contains("peekaboot.error-page.enabled=false")
                .doesNotContain("local run");
    }

    @Test
    void offersOneControlThatOpensEveryHiddenRun() {
        String page = render(view(List.of("org.springframework"), true));

        assertThat(page)
                .contains("class=\"pk-btn pk-btn--small pk-error__reveal\"")
                .contains("aria-pressed=\"false\"")
                .contains("ui/error-page/reveal.js");
    }

    /**
     * Inline for a host that forbids the fetch, linked for one that forbids inline script.
     * Asserted against the resource's own bytes, read off the classpath the same way
     * {@code PeekabootErrorView} reads them, rather than against a marker string in the
     * source: a {@code containsPattern} on the source text cannot tell a script that runs
     * from one that merely mentions the right words in a comment.
     */
    @Test
    void shipsTheRevealScriptThroughBothChannels() throws IOException {
        String page = render(view(List.of("org.springframework"), true));

        assertThat(page).contains("<script>" + revealScript() + "</script>");
        assertThat(page).contains("<script src=\"/peekaboot/ui/error-page/reveal.js\"></script>");
    }

    /**
     * Asserted against the button's own markup, not the bare class name: error-page.css'
     * {@code .pk-error__reveal} selector is inlined into every page's {@code <style>} block
     * regardless of whether the button renders, so the bare string appears there too.
     */
    @Test
    void offersNoControlWithFoldingOff() {
        String page = render(view(List.of("org.springframework"), false));

        assertThat(page)
                .doesNotContain("class=\"pk-btn pk-btn--small pk-error__reveal\"")
                .doesNotContain("reveal.js");
    }

    /** Folding can be on and still hide nothing - an exclusion list that matches no frame is the same as fold=false here. */
    @Test
    void offersNoControlWhereFoldingHidesNothing() {
        String page = render(view(List.of("no.such.package"), true));

        assertThat(page)
                .doesNotContain("class=\"pk-btn pk-btn--small pk-error__reveal\"")
                .doesNotContain("reveal.js");
    }

    /**
     * The control's presence has to come from the folding's own answer, not a search for its
     * CSS class name in the rendered markup - an exception message spelling that literal class
     * would otherwise ship the control and both script tags on a page with nothing to reveal.
     */
    @Test
    void offersNoControlWhenTheMessageSpellsTheHiddenRunsOwnClassName() {
        String page =
                render(view(List.of("no.such.package"), true), exceptionWithFrameworkFrames("pk-stack-trace__hidden"));

        assertThat(page)
                .doesNotContain("class=\"pk-btn pk-btn--small pk-error__reveal\"")
                .doesNotContain("reveal.js");
    }

    /** The trace's first line repeats the message, so a message spelling the script placeholder must ship no extra script. */
    @Test
    void shipsNoExtraScriptForAPlaceholderLookingMessage() {
        String page = render(
                view(List.of("org.springframework"), true), exceptionWithFrameworkFrames("{{REVEAL_SCRIPT_TAGS}}"));

        assertThat(page)
                .contains("{{REVEAL_SCRIPT_TAGS}}")
                .containsOnlyOnce("<script>")
                .containsOnlyOnce("<script src=\"/peekaboot/ui/error-page/reveal.js\">");
    }

    private static String revealScript() throws IOException {
        try (InputStream in = PeekabootErrorViewTest.class.getResourceAsStream(
                PeekabootPaths.CLASSPATH_ROOT + "/ui/error-page/reveal.js")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private PeekabootErrorView view(List<String> exclusions, boolean fold) {
        return new PeekabootErrorView(
                new DefaultErrorAttributes(),
                StackTraceRules.resolve(fold, exclusions, null, List.of("com.example")),
                PeekabootPaths.defaults(),
                new MaskingEngine());
    }

    /**
     * Renders {@code view} for a request whose exception carries a synthetic trace of one
     * application frame and a run of framework frames - real enough to fold, without depending
     * on whatever frames the JUnit runner itself happens to be on the stack with.
     */
    private String render(PeekabootErrorView view) {
        return render(view, exceptionWithFrameworkFrames("boom"));
    }

    private String render(PeekabootErrorView view, Throwable exception) {
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, exception);
        MockHttpServletResponse rendered = new MockHttpServletResponse();
        try {
            view.render(Map.of(), request, rendered);
            return rendered.getContentAsString();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** One application frame and a run of framework frames, thrown with {@code message}. */
    private static Throwable exceptionWithFrameworkFrames(String message) {
        IllegalStateException exception = new IllegalStateException(message);
        exception.setStackTrace(new StackTraceElement[] {
            new StackTraceElement("com.example.Widget", "process", "Widget.java", 10),
            new StackTraceElement(
                    "org.springframework.web.servlet.DispatcherServlet", "doDispatch", "DispatcherServlet.java", 1234),
            new StackTraceElement(
                    "org.springframework.web.servlet.FrameworkServlet", "processRequest", "FrameworkServlet.java", 1000)
        });
        return exception;
    }
}
