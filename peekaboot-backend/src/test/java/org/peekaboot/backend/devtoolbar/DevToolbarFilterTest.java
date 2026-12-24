package org.peekaboot.backend.devtoolbar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.peekaboot.backend.testsupport.Requests.get;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.testsupport.CurrentSpans;
import org.peekaboot.backend.testsupport.FailingWriteResponse;
import org.peekaboot.backend.testsupport.Requests;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.tags.StaticResourceMarker;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.filter.ServerHttpObservationFilter;

@ExtendWith(MockitoExtension.class)
class DevToolbarFilterTest {

    ToolbarDataProvider toolbarDataProvider =
            new ToolbarDataProvider(new PeekabootTracingProperties(), new MaskingEngine(), false);

    @Mock
    Tracer tracer;

    @Mock
    FilterChain chain;

    MockHttpServletRequest request;
    MockHttpServletResponse response;
    DevToolbarFilter filter;

    @BeforeEach
    void setUp() {
        filter = filterWith(toolbarDataProvider, PeekabootPaths.DEFAULT_SWAGGER_UI_PATH);
        request = get("/users/123");
        response = new MockHttpServletResponse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/static/app.js",
                "/static/style.css",
                "/webjars/jquery/jquery.min.js",
                "/actuator/health",
                "/actuator/info",
                "/peekaboot/api/traces",
                "/peekaboot/ui/dashboard/index.html",
                "/error"
            })
    void skipsExcludedPaths(String path) throws Exception {
        request = get(path);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {".css", ".js", ".ico", ".png", ".jpg", ".jpeg", ".gif", ".svg", ".woff", ".woff2", ".ttf", ".eot"
            })
    void skipsStaticFileExtensions(String extension) throws Exception {
        request = get("/app/file" + extension);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @Test
    void skipsAjaxRequests() throws Exception {
        request.addHeader("X-Requested-With", "XMLHttpRequest");

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    /** A client the access rule keeps off the dashboard gets the page as the application wrote it. */
    @Test
    void aRequestTheAccessRuleRefusesGetsNoBar() throws Exception {
        DevToolbarFilter refusing = new DevToolbarFilter(
                toolbarDataProvider,
                tracer,
                PeekabootPaths.defaults(),
                PeekabootPaths.DEFAULT_SWAGGER_UI_PATH,
                PeekabootPaths.DEFAULT_API_DOCS_PATH,
                request -> false);
        chainWritesHtml("<html><body></body></html>");

        refusing.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).isEqualTo("<html><body></body></html>");
    }

    /**
     * Peekaboot's own endpoints stay excluded behind a context path: the filter matches on
     * the container's mapped, context-relative path rather than the raw request URI - which
     * is also what keeps a {@code /x/../peekaboot/...} spelling from slipping past.
     */
    @Test
    void skipsPeekabootPathsBehindAContextPath() throws Exception {
        request.setContextPath("/app");
        request.setRequestURI("/app/peekaboot/ui/dashboard/index.html");
        request.setServletPath("/peekaboot/ui/dashboard/index.html");

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    /** Every URL the bar carries - script, sheets, links, API base - has to sit behind the context path. */
    @Test
    void prefixesTheBarsUrlsWithTheContextPath() throws Exception {
        request.setContextPath("/app");
        request.setRequestURI("/app/users/123");
        request.setServletPath("/users/123");
        chainWritesHtml("<html><body></body></html>");

        filter.doFilter(request, response, chain);

        String result = response.getContentAsString();
        assertThat(result).contains("<script src=\"/app/peekaboot/ui/toolbar/toolbar.js\" type=\"module\"></script>");
        assertThat(result).contains("href=\"/app/peekaboot/ui/assets/tokens.css\"");
        assertThat(result).contains("\"basePath\":\"/app/peekaboot\"");
        assertThat(result).contains("\"path\":\"/app/users/123\"");
    }

    @Test
    void skipsNonHtmlResponses() throws Exception {
        request = get("/api/users");
        chainWrites("application/json", "{\"id\":1}");

        filter.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).isEqualTo("{\"id\":1}");
    }

    /** A body written under no declared content type is not known to be HTML; it is served as written. */
    @Test
    void aBodyWithoutADeclaredContentTypeGetsNoToolbar() throws Exception {
        doAnswer(invocation -> {
                    ContentBufferingResponseWrapper wrapper = invocation.getArgument(1);
                    wrapper.getWriter().write("<html><body>untyped</body></html>");
                    return null;
                })
                .when(chain)
                .doFilter(eq(request), any());

        filter.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).isEqualTo("<html><body>untyped</body></html>");
    }

    @Test
    void injectsToolbarIntoHtmlResponse() throws Exception {
        chainWritesHtml("<html><body><h1>Hello</h1></body></html>");

        filter.doFilter(request, response, chain);

        String result = response.getContentAsString();
        assertThat(result).contains("<!-- Peekaboot Dev Toolbar -->");
        assertThat(result).contains("id=\"peekaboot-toolbar-data\"");
        assertThat(result).contains("<script src=\"/peekaboot/ui/toolbar/toolbar.js\" type=\"module\"></script>");
        assertThat(result).contains("<h1>Hello</h1>");
        assertThat(result).endsWith("</body></html>");
    }

    @Test
    void resolvesTraceIdFromCurrentSpanWhenPresent() throws Exception {
        CurrentSpans.stub(tracer, "abc123traceid");
        chainWritesHtml("<html><body><h1>Hello</h1></body></html>");

        filter.doFilter(request, response, chain);

        // resolved traceId must reach the real, injected toolbar JSON
        assertThat(response.getContentAsString()).contains("abc123traceid");
    }

    /** Read once, as the request arrives: a handler that closes the scope must not cost the bar its trace id. */
    @Test
    void reportsTheTraceIdCurrentWhenTheRequestArrived() throws Exception {
        Span span = CurrentSpans.span("abc123traceid");
        when(tracer.currentSpan()).thenReturn(span, (Span) null);
        chainWritesHtml("<html><body><h1>Hello</h1></body></html>");

        filter.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).contains("\"traceId\":\"abc123traceid\"");
    }

    @Test
    void injectsBeforeBodyTagDespiteLengthChangingLowercase() throws Exception {
        // 'İ' (U+0130) lowercases to two characters; the </body> index must be
        // computed on the original string, not a lowercased copy
        chainWrites("text/html;charset=UTF-8", "<html><BODY>İİİ</BODY></html>");

        filter.doFilter(request, response, chain);

        String result = response.getContentAsString();
        assertThat(result).contains("<!-- Peekaboot Dev Toolbar -->");
        assertThat(result.indexOf("<!-- Peekaboot Dev Toolbar -->"))
                .isLessThan(result.toLowerCase(Locale.ROOT).indexOf("</body>"));
        assertThat(result).endsWith("</BODY></html>");
    }

    @Test
    void preservesResponseCharsetWhenInjecting() throws Exception {
        chainWrites("text/html;charset=ISO-8859-1", "<html><body>Käse</body></html>");

        filter.doFilter(request, response, chain);

        // the declared charset stays ISO-8859-1, so the body must be encoded with it
        String result = new String(response.getContentAsByteArray(), StandardCharsets.ISO_8859_1);
        assertThat(result).contains("Käse");
        assertThat(result).contains("<!-- Peekaboot Dev Toolbar -->");
    }

    /** The bar's own text has to arrive whole on a page whose charset has no ellipsis and no dash. */
    @Test
    void theBarSurvivesAPageInLatin1() throws Exception {
        chainWrites("text/html;charset=ISO-8859-1", "<html><body>café</body></html>");

        filter.doFilter(request, response, chain);

        assertThat(new String(response.getContentAsByteArray(), StandardCharsets.ISO_8859_1))
                .contains("café")
                .contains("Waiting for request&hellip;")
                .contains("could not start &mdash; sign in")
                .doesNotContain("request?");
    }

    /** A Content-Length counted in characters would cut a UTF-8 page short of its last bytes. */
    @Test
    void contentLengthCountsTheEncodedBytesOfAMultibyteBody() throws Exception {
        chainWrites("text/html;charset=UTF-8", "<html><body>Käse €</body></html>");

        filter.doFilter(request, response, chain);

        byte[] body = response.getContentAsByteArray();
        assertThat(body.length).isGreaterThan(new String(body, StandardCharsets.UTF_8).length());
        assertThat(response.getContentLength()).isEqualTo(body.length);
    }

    @Test
    void leavesAResponseWithoutABodyTagAlone() throws Exception {
        request = get("/fragment");
        String htmlFragment = "<div>Just a fragment</div>";
        chainWritesHtml(htmlFragment);

        filter.doFilter(request, response, chain);

        String result = response.getContentAsString();
        assertThat(result).isEqualTo(htmlFragment);
        assertThat(result).doesNotContain("Peekaboot");
    }

    /** A range of a page carries a Content-Range that describes the bytes the handler wrote. */
    @Test
    void leavesAPartialContentResponseAlone() throws Exception {
        String range = "<html><body><h1>Hello</h1></body></html>";
        doAnswer(invocation -> {
                    ContentBufferingResponseWrapper wrapper = invocation.getArgument(1);
                    wrapper.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
                    wrapper.setHeader("Content-Range", "bytes 0-39/200");
                    wrapper.setContentType("text/html");
                    wrapper.getWriter().write(range);
                    return null;
                })
                .when(chain)
                .doFilter(eq(request), any());

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_PARTIAL_CONTENT);
        assertThat(response.getHeader("Content-Range")).isEqualTo("bytes 0-39/200");
        assertThat(response.getContentAsString()).isEqualTo(range);
    }

    /** An error page is a page: the bar goes in and says which status the request ended with. */
    @Test
    void theToolbarIsInjectedIntoAnErrorPageWithItsStatus() throws Exception {
        doAnswer(invocation -> {
                    ContentBufferingResponseWrapper wrapper = invocation.getArgument(1);
                    wrapper.setStatus(404);
                    wrapper.setContentType("text/html");
                    wrapper.getWriter().write("<html><body><h1>Not here</h1></body></html>");
                    return null;
                })
                .when(chain)
                .doFilter(eq(request), any());

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString())
                .contains("<!-- Peekaboot Dev Toolbar -->")
                .contains("\"status\":404");
    }

    @Test
    void servesTheOriginalPageWhenTheToolbarCannotBeGenerated() throws Exception {
        // ToolbarDataProvider is a plain, real class with no injectable failure point;
        // a locally-scoped mock is needed here to force the error path this test targets.
        ToolbarDataProvider throwingProvider = mock(ToolbarDataProvider.class);
        when(throwingProvider.getToolbarSummaryJson(any(), any(), any(), any(Integer.class), any()))
                .thenThrow(new RuntimeException("Provider error"));
        DevToolbarFilter throwingFilter = filterWith(throwingProvider, PeekabootPaths.DEFAULT_SWAGGER_UI_PATH);
        String htmlContent = "<html><body><h1>Hello</h1></body></html>";
        chainWritesHtml(htmlContent);

        try (LogCapture capture = LogCapture.attach(DevToolbarFilter.class)) {
            throwingFilter.doFilter(request, response, chain);

            assertThat(response.getContentAsString()).isEqualTo(htmlContent);
            assertThat(capture.appender().list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage()).isEqualTo("Failed to generate toolbar HTML");
                assertThat(event.getThrowableProxy().getMessage()).isEqualTo("Provider error");
            });
        }
    }

    /**
     * A template engine writes progressively, so a template that throws halfway leaves a
     * partial page in the buffer. Committing that partial page as a 200 would take the
     * container's error page - the one thing that tells the developer what broke - off the
     * table; the buffer is dropped and the exception left to the container instead.
     */
    @Test
    void doesNotCommitAPartialPageWhenTheChainThrows() throws Exception {
        doAnswer(invocation -> {
                    ContentBufferingResponseWrapper wrapper = invocation.getArgument(1);
                    wrapper.setContentType("text/html");
                    wrapper.getWriter().write("<html><body><h1>Half a page");
                    throw new ServletException("template blew up");
                })
                .when(chain)
                .doFilter(eq(request), any());

        assertThatThrownBy(() -> filter.doFilter(request, response, chain))
                .isInstanceOf(ServletException.class)
                .hasMessage("template blew up");

        assertThat(response.getContentAsByteArray()).isEmpty();
        assertThat(response.containsHeader("Content-Length")).isFalse();
    }

    /**
     * A browser that navigates away mid-response closes the socket; the container surfaces
     * that as an IOException from the write. Nothing went wrong on the server, so it is a
     * DEBUG line without a stack trace - and no second write onto a dead connection.
     */
    @Test
    void aClientAbortWhileWritingTheInjectedPageIsNotAFailure() throws Exception {
        String message = assertHandledAsClientAbort(new org.apache.catalina.connector.ClientAbortException());

        assertThat(message)
                .isEqualTo("Client closed the connection before the toolbar could be written: GET /users/123");
    }

    /** ClientAbortException is Tomcat's; another container reports the same thing as a plain IOException. */
    @Test
    void aBrokenPipeFromAnotherContainerIsAClientAbortToo() throws Exception {
        assertHandledAsClientAbort(new IOException("Broken pipe"));
    }

    /**
     * Containers and shaded copies package their abort exceptions wherever they like;
     * the simple name is the recognisable part, so it decides on its own.
     */
    @Test
    void aClientAbortExceptionInAForeignPackageIsAClientAbortToo() throws Exception {
        assertHandledAsClientAbort(new ClientAbortException());
    }

    /** Jetty's EofException carries no message, so only its simple name can identify it. */
    @Test
    void anEofExceptionInAForeignPackageIsAClientAbortToo() throws Exception {
        assertHandledAsClientAbort(new EofException());
    }

    /** Spring reports a response it can no longer write to with a type of its own, in its own words. */
    @Test
    void aResponseSpringCallsUnusableIsAClientAbortToo() throws Exception {
        assertHandledAsClientAbort(new AsyncRequestNotUsableException("response not usable"));
    }

    /** The JDK words a reset without the "by peer" Spring looks for. */
    @Test
    void aConnectionResetInTheJdksWordsIsAClientAbortToo() throws Exception {
        assertHandledAsClientAbort(new SocketException("Connection reset"));
    }

    /** Windows words the hang-up its own way; the JDK passes that wording through. */
    @Test
    void aWindowsConnectionAbortIsAClientAbortToo() throws Exception {
        assertHandledAsClientAbort(
                new IOException("An established connection was aborted by the software in your host machine"));
    }

    /** Once bytes have gone out there is no response left to fall back to; the failure is reported once. */
    @Test
    void aWriteFailureOnACommittedResponseIsWarnedAboutOnceAndNotRetried() throws Exception {
        FailingWriteResponse committed = new FailingWriteResponse(new IOException("disk full"), true);
        response = committed;
        chainWritesHtml("<html><body></body></html>");

        try (LogCapture capture = LogCapture.attach(DevToolbarFilter.class)) {
            filter.doFilter(request, response, chain);

            assertThat(capture.appender().list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Failed to inject dev toolbar, returning original response");
                assertThat(event.getThrowableProxy().getMessage()).isEqualTo("disk full");
            });
        }
        assertThat(committed.writeAttempts()).isEqualTo(1);
    }

    /** With nothing committed yet, the page the handler produced still gets out, minus the toolbar. */
    @Test
    void aWriteFailureBeforeAnythingWasCommittedFallsBackToTheOriginalPage() throws Exception {
        FailingWriteResponse hiccup = new FailingWriteResponse(new IOException("hiccup"), false);
        response = hiccup;
        String htmlContent = "<html><body></body></html>";
        chainWritesHtml(htmlContent);

        try (LogCapture capture = LogCapture.attach(DevToolbarFilter.class)) {
            filter.doFilter(request, response, chain);

            assertThat(capture.appender().list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getThrowableProxy().getMessage()).isEqualTo("hiccup");
            });
        }
        assertThat(hiccup.writeAttempts()).isEqualTo(2);
        assertThat(response.getContentAsString()).isEqualTo(htmlContent);
    }

    @Test
    void passesAsyncResponsesThroughWithoutInjection() throws Exception {
        request = get("/sse/stream");
        request.setAsyncStarted(true);

        filter.doFilter(request, response, chain);

        // The async handler keeps writing through the wrapper after doFilter
        // returned; the bytes must reach the real response.
        ArgumentCaptor<ServletResponse> captor = ArgumentCaptor.forClass(ServletResponse.class);
        verify(chain).doFilter(eq(request), captor.capture());
        ContentBufferingResponseWrapper wrapper = (ContentBufferingResponseWrapper) captor.getValue();
        wrapper.getOutputStream().write("async data".getBytes(StandardCharsets.UTF_8));

        assertThat(response.getContentAsString()).isEqualTo("async data");
    }

    @Test
    void streamsNonHtmlResponsesDuringRequest() throws Exception {
        request = get("/api/stream");
        doAnswer(invocation -> {
                    ContentBufferingResponseWrapper wrapper = invocation.getArgument(1);
                    wrapper.setContentType("text/event-stream");
                    wrapper.getOutputStream().write("data: tick\n\n".getBytes(StandardCharsets.UTF_8));
                    wrapper.flushBuffer();
                    // must be visible to the client while the handler is still running
                    assertThat(response.getContentAsString()).isEqualTo("data: tick\n\n");
                    return null;
                })
                .when(chain)
                .doFilter(eq(request), any());

        filter.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).isEqualTo("data: tick\n\n");
    }

    @Test
    void injectsIdleModeToolbarForSwaggerUi() throws Exception {
        request = get("/swagger-ui/index.html");
        chainWritesHtml("<html><body><div id=\"swagger-ui\"></div></body></html>");

        filter.doFilter(request, response, chain);

        String result = response.getContentAsString();
        assertThat(result).contains("<!-- Peekaboot Dev Toolbar -->");
        assertThat(result).contains("\"idle\":true");
        assertThat(result).contains("<script src=\"/peekaboot/ui/toolbar/toolbar.js\" type=\"module\"></script>");
    }

    /** Its own request leaves no trace, so the bar idles like Swagger UI's rather than naming one. */
    @Test
    void injectsIdleModeToolbarForAStaticPageThatLeavesNoTrace() throws Exception {
        request = get("/fixtures/static-page.html");
        chainServesAStaticPage(HttpServletResponse.SC_OK);

        filter.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).contains("\"idle\":true");
    }

    @Test
    void aStaticPageAnsweredWithAnErrorStatusReportsItsTrace() throws Exception {
        request = get("/fixtures/static-page.html");
        chainServesAStaticPage(HttpServletResponse.SC_NOT_FOUND);

        filter.doFilter(request, response, chain);

        assertThat(response.getContentAsString())
                .contains("<!-- Peekaboot Dev Toolbar -->")
                .doesNotContain("\"idle\":true");
    }

    /**
     * springdoc serves the UI under the configured path's directory plus {@code /swagger-ui}
     * (a customised {@code springdoc.swagger-ui.path=/admin/docs.html} moves the whole UI to
     * {@code /admin/swagger-ui/**}); the filter's idle-mode check has to follow it there.
     */
    @Test
    void followsACustomisedSwaggerUiPathIntoIdleMode() throws Exception {
        DevToolbarFilter customised = filterWith(toolbarDataProvider, "/admin/docs.html");
        request = get("/admin/swagger-ui/index.html");
        chainWritesHtml("<html><body><div id=\"swagger-ui\"></div></body></html>");

        customised.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).contains("\"idle\":true");
    }

    /** With the UI moved elsewhere, the default location is a regular page again. */
    @Test
    void doesNotUseIdleModeOnTheDefaultPathOnceTheSwaggerUiPathIsCustomised() throws Exception {
        DevToolbarFilter customised = filterWith(toolbarDataProvider, "/admin/docs.html");
        request = get("/swagger-ui/index.html");
        chainWritesHtml("<html><body></body></html>");

        customised.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).doesNotContain("\"idle\":true");
    }

    /** A customised path without a directory part leaves the UI at springdoc's default location. */
    @Test
    void aCustomisedPathWithoutADirectoryKeepsTheDefaultUiLocationIdle() throws Exception {
        DevToolbarFilter customised = filterWith(toolbarDataProvider, "/docs");
        request = get("/swagger-ui/index.html");
        chainWritesHtml("<html><body></body></html>");

        customised.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).contains("\"idle\":true");
    }

    /** Swagger UI's own calls go out behind the context path and the DispatcherServlet's prefix; the bar skips them there. */
    @Test
    void idleModeNamesSwaggerUisOwnCallsAsTheBrowserAddressesThem() throws Exception {
        DevToolbarFilter customised = new DevToolbarFilter(
                toolbarDataProvider,
                tracer,
                new PeekabootPaths("/actuator", "/ctx", "/app"),
                "/admin/docs.html",
                "/spec",
                request -> true);
        request = underTheDispatcherServletsPrefix("/admin/swagger-ui/index.html");
        request.setContextPath("/ctx");
        request.setRequestURI("/ctx/app/admin/swagger-ui/index.html");
        chainWritesHtml("<html><body></body></html>");

        customised.doFilter(request, response, chain);

        assertThat(response.getContentAsString())
                .contains("\"ignoredPathPrefixes\":[\"/ctx/app/admin/swagger-ui/\",\"/ctx/app/spec\"]");
    }

    /** The idle-mode check matches the container's context-relative path, like every other check here. */
    @Test
    void idleModeStillAppliesBehindAContextPath() throws Exception {
        request.setContextPath("/app");
        request.setRequestURI("/app/swagger-ui/index.html");
        request.setServletPath("/swagger-ui/index.html");
        chainWritesHtml("<html><body></body></html>");

        filter.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).contains("\"idle\":true");
    }

    @Test
    void skipsTheDashboardUnderTheDispatcherServletsPrefix() throws Exception {
        request = underTheDispatcherServletsPrefix("/peekaboot/ui/dashboard/index.html");

        filterUnderTheDispatcherServletsPrefix().doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    /** The bar loads from where the dashboard is served, which the DispatcherServlet's prefix moves. */
    @Test
    void pointsTheBarAtTheDashboardUnderTheDispatcherServletsPrefix() throws Exception {
        request = underTheDispatcherServletsPrefix("/users/123");
        chainWritesHtml("<html><body></body></html>");

        filterUnderTheDispatcherServletsPrefix().doFilter(request, response, chain);

        assertThat(response.getContentAsString())
                .contains("<script src=\"/app/peekaboot/ui/toolbar/toolbar.js\" type=\"module\"></script>");
    }

    @Test
    void idleModeFollowsSwaggerUiUnderTheDispatcherServletsPrefix() throws Exception {
        request = underTheDispatcherServletsPrefix("/swagger-ui/index.html");
        chainWritesHtml("<html><body></body></html>");

        filterUnderTheDispatcherServletsPrefix().doFilter(request, response, chain);

        assertThat(response.getContentAsString()).contains("\"idle\":true");
    }

    @Test
    void doesNotUseIdleModeForRegularPages() throws Exception {
        chainWritesHtml("<html><body></body></html>");

        filter.doFilter(request, response, chain);

        assertThat(response.getContentAsString()).doesNotContain("\"idle\":true");
    }

    /**
     * The error dispatch renders the page, so that is where the bar has to go in - reporting
     * the request that failed, not the /error dispatch that followed it. Spring's observation
     * filter opens no scope for this dispatch, so the trace id comes from the attribute the
     * first dispatch left behind.
     */
    @Test
    void theErrorDispatchGetsTheBarForTheRequestThatFailed() throws Exception {
        request = Requests.request("POST", "/users/123");
        CurrentSpans.stub(tracer, "abc123");

        filter.doFilter(request, response, chain);

        MockHttpServletResponse errorResponse = new MockHttpServletResponse();
        errorResponse.setStatus(500);
        request.setDispatcherType(DispatcherType.ERROR);
        request.setRequestURI("/error");
        request.setServletPath("/error");
        // No scope is open on the real ERROR dispatch; a correct implementation never
        // consults the tracer here, so this stubbing is deliberately left unconsumed.
        lenient().when(tracer.currentSpan()).thenReturn(null);
        chainWritesHtml("<html><body><h1>Whoops</h1></body></html>");

        filter.doFilter(request, errorResponse, chain);

        assertThat(errorResponse.getContentAsString())
                .contains("<!-- Peekaboot Dev Toolbar -->")
                .contains("\"path\":\"/users/123\"")
                .contains("\"method\":\"POST\"")
                .contains("\"status\":500")
                .contains("\"traceId\":\"abc123\"");
    }

    /**
     * No attribute means the first dispatch never wanted a bar - an asset, an XHR, Peekaboot's
     * own path. The error dispatch's own URI is rewritten to {@code /error}, as a real
     * container does; the request that was actually skipped stays {@code /peekaboot/api/traces}.
     */
    @Test
    void anErrorDispatchForASkippedRequestGetsNoBar() throws Exception {
        request = get("/peekaboot/api/traces");
        filter.doFilter(request, response, chain);

        MockHttpServletResponse errorResponse = new MockHttpServletResponse();
        errorResponse.setStatus(404);
        request.setDispatcherType(DispatcherType.ERROR);
        request.setRequestURI("/error");
        request.setServletPath("/error");
        chainWritesHtml("<html><body>gone</body></html>");

        filter.doFilter(request, errorResponse, chain);

        assertThat(errorResponse.getContentAsString()).doesNotContain("Peekaboot Dev Toolbar");
    }

    /**
     * Stand-ins carrying the abort exceptions' simple names in a package no container
     * uses: only the simple name may matter to the recognition.
     */
    private static final class ClientAbortException extends IOException {}

    private static final class EofException extends IOException {}

    /** The chain as Spring's resource handler runs under {@link ServerHttpObservationFilter}: marked, then answered. */
    private void chainServesAStaticPage(int status) throws Exception {
        request.setAttribute(
                ServerHttpObservationFilter.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE,
                new ServerRequestObservationContext(request, response));
        doAnswer(invocation -> {
                    HttpServletResponse target = invocation.getArgument(1);
                    StaticResourceMarker.mark(request);
                    target.setStatus(status);
                    target.setContentType("text/html");
                    target.getWriter().write("<html><body><h1>Static</h1></body></html>");
                    return null;
                })
                .when(chain)
                .doFilter(eq(request), any());
    }

    /** {@code chainWrites("text/html", content)} — the common case for the tests above. */
    private void chainWritesHtml(String content) throws Exception {
        chainWrites("text/html", content);
    }

    /**
     * Makes {@code chain.doFilter} write {@code content} with the given content type onto
     * whatever response the filter passes down - wrapped for injection, or the raw response
     * on a path the filter never wraps.
     */
    private void chainWrites(String contentType, String content) throws Exception {
        doAnswer(invocation -> {
                    HttpServletResponse target = invocation.getArgument(1);
                    target.setContentType(contentType);
                    target.getWriter().write(content);
                    return null;
                })
                .when(chain)
                .doFilter(eq(request), any());
    }

    /** A client abort surfaces as a single DEBUG line without a stack trace, and no retry; returns that line. */
    private String assertHandledAsClientAbort(IOException failure) throws Exception {
        FailingWriteResponse aborted = new FailingWriteResponse(failure, false);
        response = aborted;
        chainWritesHtml("<html><body></body></html>");

        try (LogCapture capture = LogCapture.attach(DevToolbarFilter.class, Level.DEBUG)) {
            filter.doFilter(request, response, chain);

            assertThat(aborted.writeAttempts()).isEqualTo(1);
            return assertThat(capture.appender().list)
                    .singleElement()
                    .satisfies(event -> {
                        assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
                        assertThat(event.getThrowableProxy()).isNull();
                    })
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .actual();
        }
    }

    /** Every path default in place, with springdoc's UI configured at {@code swaggerUiPath}. */
    private DevToolbarFilter filterWith(ToolbarDataProvider provider, String swaggerUiPath) {
        return new DevToolbarFilter(
                provider,
                tracer,
                PeekabootPaths.defaults(),
                swaggerUiPath,
                PeekabootPaths.DEFAULT_API_DOCS_PATH,
                request -> true);
    }

    /** Under spring.mvc.servlet.path the container maps the DispatcherServlet's prefix as the servlet path. */
    private static MockHttpServletRequest underTheDispatcherServletsPrefix(String pathInfo) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/app" + pathInfo);
        request.setServletPath("/app");
        request.setPathInfo(pathInfo);
        return request;
    }

    private DevToolbarFilter filterUnderTheDispatcherServletsPrefix() {
        return new DevToolbarFilter(
                toolbarDataProvider,
                tracer,
                new PeekabootPaths("/actuator", "", "/app"),
                PeekabootPaths.DEFAULT_SWAGGER_UI_PATH,
                PeekabootPaths.DEFAULT_API_DOCS_PATH,
                request -> true);
    }
}
