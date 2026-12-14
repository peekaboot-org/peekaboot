package org.peekaboot.backend.devtoolbar;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.tracing.tags.StaticResourceMarker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.util.DisconnectedClientHelper;

public class DevToolbarFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(DevToolbarFilter.class);

    private static final String BODY_END_TAG = "</body>";

    // The error page renders on the ERROR dispatch, which follows the REQUEST dispatch that
    // actually failed; this is where that request's identity is stashed for the bar to find.
    private static final String ORIGINAL_REQUEST_ATTRIBUTE = DevToolbarFilter.class.getName() + ".originalRequest";

    private static final Set<String> EXCLUDED_EXTENSIONS =
            Set.of(".css", ".js", ".ico", ".png", ".jpg", ".jpeg", ".gif", ".svg", ".woff", ".woff2", ".ttf", ".eot");

    private final ToolbarDataProvider toolbarDataProvider;
    private final Tracer tracer;
    private final PeekabootPaths paths;
    private final String swaggerUiPrefix;
    private final String apiDocsPath;
    private final Predicate<HttpServletRequest> barPermitted;
    // Reads the bar's stylesheets off the classpath once, at construction, and caches the
    // rendered fragment's CSS; there is one filter instance per application.
    private final ToolbarShell toolbarShell = new ToolbarShell();

    /**
     * @param swaggerUiPath the effective {@code springdoc.swagger-ui.path}, for the idle-mode check
     * @param apiDocsPath the effective {@code springdoc.api-docs.path}, whose calls idle mode ignores
     * @param barPermitted whether the client behind a request may see the bar, which reports
     *     what the dashboard holds and links into it
     */
    public DevToolbarFilter(
            ToolbarDataProvider toolbarDataProvider,
            Tracer tracer,
            PeekabootPaths paths,
            String swaggerUiPath,
            String apiDocsPath,
            Predicate<HttpServletRequest> barPermitted) {
        this.toolbarDataProvider = toolbarDataProvider;
        this.tracer = tracer;
        this.paths = paths;
        this.swaggerUiPrefix = swaggerUiPrefix(swaggerUiPath);
        this.apiDocsPath = apiDocsPath;
        this.barPermitted = barPermitted;
    }

    /**
     * Where springdoc serves the UI for a given {@code springdoc.swagger-ui.path}: the
     * configured path's directory part plus {@code /swagger-ui/}. springdoc's
     * {@code AbstractSwaggerWelcome.calculateUiRootCommon} takes everything before the
     * path's last {@code /} as the UI root, and the swagger-ui resource handlers sit under
     * that root - so the default {@code /swagger-ui.html} yields {@code /swagger-ui/},
     * while {@code /admin/docs.html} moves the whole UI to {@code /admin/swagger-ui/}.
     */
    static String swaggerUiPrefix(String swaggerUiPath) {
        int lastSlash = swaggerUiPath.lastIndexOf('/');
        String directory = lastSlash > 0 ? swaggerUiPath.substring(0, lastSlash) : "";
        return directory + "/swagger-ui/";
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        if (!(request instanceof HttpServletRequest httpRequest)
                || !(response instanceof HttpServletResponse httpResponse)) {
            log.trace("Skipping non-HTTP request");
            chain.doFilter(request, response);
            return;
        }

        if (httpRequest.getDispatcherType() == DispatcherType.ERROR) {
            // Absent for a request this filter's REQUEST-dispatch pass skipped (shouldSkip,
            // an XHR) - or, the largest category, never reached at all: this filter sits at
            // LOWEST_PRECEDENCE, so Spring Security's own filters, a 401/403 chief among
            // them, can already have short-circuited the chain before that pass ever runs.
            if (httpRequest.getAttribute(ORIGINAL_REQUEST_ATTRIBUTE) instanceof OriginalRequest original) {
                inject(httpRequest, httpResponse, chain, original);
            } else {
                chain.doFilter(request, response);
            }
            return;
        }

        if (shouldSkip(httpRequest)) {
            chain.doFilter(request, response);
            return;
        }

        // Read here, not after the chain: an exception never comes back through this filter,
        // and the error dispatch that renders the page has no observation scope of its own.
        OriginalRequest original =
                new OriginalRequest(httpRequest.getMethod(), httpRequest.getRequestURI(), currentTraceId());
        httpRequest.setAttribute(ORIGINAL_REQUEST_ATTRIBUTE, original);

        log.trace("DevToolbarFilter processing: {} {}", httpRequest.getMethod(), httpRequest.getRequestURI());
        inject(httpRequest, httpResponse, chain, original);
    }

    /**
     * Buffers the response, runs the chain, and injects the bar for {@code original} rather than
     * whatever the current dispatch's own request says, so the ERROR dispatch reports the REQUEST
     * dispatch that actually failed.
     */
    private void inject(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain, OriginalRequest original)
            throws IOException, ServletException {

        ContentBufferingResponseWrapper wrappedResponse = new ContentBufferingResponseWrapper(response);

        // Deliberately not a finally: a handler that throws mid-render leaves a partial page
        // in the buffer, and committing it as a 200 would take the container's error page
        // away from the developer. The buffer is dropped and the exception propagates.
        chain.doFilter(request, wrappedResponse);

        try {
            if (request.isAsyncStarted()) {
                // async handlers keep writing after this filter returns;
                // hand the response over and skip injection
                wrappedResponse.enablePassthrough();
            } else if (!wrappedResponse.isPassthrough()) {
                processResponse(request, wrappedResponse, original);
            }
        } catch (Exception e) {
            if (isClientAbort(e)) {
                log.debug(
                        "Client closed the connection before the toolbar could be written: {} {}",
                        original.method(),
                        original.uri());
            } else {
                log.warn("Failed to inject dev toolbar, returning original response", e);
                if (!response.isCommitted()) {
                    wrappedResponse.copyBodyToResponse();
                }
            }
        }
    }

    private String currentTraceId() {
        Span currentSpan = tracer.currentSpan();
        return currentSpan != null ? currentSpan.context().traceId() : null;
    }

    /**
     * The request that reached the application, captured while the REQUEST dispatch runs so
     * the ERROR dispatch that renders the error page can report it instead of the
     * {@code /error} dispatch that follows.
     */
    record OriginalRequest(String method, String uri, String traceId) {}

    /**
     * Whether the write failed because the client hung up - a browser navigating away
     * mid-response - rather than because of anything on this side. No portable type says so:
     * Tomcat wraps it in its own ClientAbortException, Jetty throws its EofException, other
     * containers surface the socket error itself. Spring keeps the list of those names and
     * wordings, so it is asked first.
     */
    private static boolean isClientAbort(Throwable failure) {
        if (DisconnectedClientHelper.isClientDisconnectedException(failure)) {
            return true;
        }
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof IOException && saysClientWentAway(t.getMessage())) {
                return true;
            }
        }
        return false;
    }

    /** The two wordings Spring's list lacks. */
    private static boolean saysClientWentAway(String message) {
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        // "connection reset": the JDK's own SocketException text, which Spring reads only
        // with "by peer". "connection was aborted": Windows' "An established connection was
        // aborted by the software in your host machine", passed through by the JDK
        return lower.contains("connection reset") || lower.contains("connection was aborted");
    }

    private boolean shouldSkip(HttpServletRequest request) {
        String path = PeekabootPaths.pathWithinApplication(request);

        if (paths.isExcluded(path)) {
            return true;
        }

        String lowerPath = path.toLowerCase(Locale.ROOT);
        for (String ext : EXCLUDED_EXTENSIONS) {
            if (lowerPath.endsWith(ext)) {
                return true;
            }
        }

        String xRequestedWith = request.getHeader("X-Requested-With");
        return "XMLHttpRequest".equalsIgnoreCase(xRequestedWith) || !barPermitted.test(request);
    }

    private void processResponse(
            HttpServletRequest request, ContentBufferingResponseWrapper wrappedResponse, OriginalRequest original)
            throws IOException {

        wrappedResponse.flushBuffer();

        log.trace("Response content-type: {} for {}", wrappedResponse.getContentType(), original.uri());

        if (wrappedResponse.getStatus() == HttpServletResponse.SC_PARTIAL_CONTENT) {
            // Content-Range numbers the bytes the handler wrote; a bar in between shifts them.
            log.trace("Skipping toolbar injection - partial content");
            wrappedResponse.copyBodyToResponse();
            return;
        }

        // a page that leaves no trace has none to name, Swagger UI's own among them
        boolean idle =
                isSwaggerUi(request) || StaticResourceMarker.leavesNoTrace(request, wrappedResponse.getStatus(), false);

        if (!wrappedResponse.isHtml()) {
            log.trace("Skipping toolbar injection - not HTML: {}", wrappedResponse.getContentType());
            wrappedResponse.copyBodyToResponse();
            return;
        }

        String content = wrappedResponse.getContentAsString();
        log.trace("Response content length: {} chars", content.length());

        int bodyEndIndex = lastIndexOfIgnoreCase(content, BODY_END_TAG);

        if (bodyEndIndex == -1) {
            log.trace("Skipping toolbar injection - no </body> tag found");
            wrappedResponse.copyBodyToResponse();
            return;
        }

        log.trace("Injecting toolbar at position {} with traceId: {}", bodyEndIndex, original.traceId());

        String toolbarHtml;
        try {
            toolbarHtml = toolbarHtml(request, wrappedResponse, original, idle);
        } catch (Exception e) {
            log.warn("Failed to generate toolbar HTML", e);
            wrappedResponse.copyBodyToResponse();
            return;
        }

        String modifiedContent = content.substring(0, bodyEndIndex) + toolbarHtml + content.substring(bodyEndIndex);

        // encode with the response's declared charset, not blindly UTF-8
        byte[] modifiedBytes = modifiedContent.getBytes(wrappedResponse.charset());
        wrappedResponse.copyBodyToResponse(modifiedBytes);

        log.trace("Toolbar injected successfully for {}", original.uri());
    }

    /**
     * Case-insensitive lastIndexOf on the original string; a lowercased copy
     * is not length-preserving for all characters (e.g. U+0130).
     */
    private static int lastIndexOfIgnoreCase(String content, String search) {
        for (int i = content.length() - search.length(); i >= 0; i--) {
            if (content.regionMatches(true, i, search, 0, search.length())) {
                return i;
            }
        }
        return -1;
    }

    /** An idle bar has no request of its own to report, so it waits until one of the page's calls returns a trace. */
    private String toolbarHtml(
            HttpServletRequest request,
            ContentBufferingResponseWrapper response,
            OriginalRequest original,
            boolean idle) {
        String basePath = paths.basePath(request);
        String json = idle
                ? toolbarDataProvider.getIdleModeJson(basePath, swaggerUisOwnPathPrefixes(request))
                : toolbarDataProvider.getToolbarSummaryJson(
                        basePath, original.method(), original.uri(), response.getStatus(), original.traceId());
        return toolbarShell.render(basePath, json);
    }

    /**
     * Swagger UI's own calls, as the browser addresses them: the server records them like any
     * other request, so idle mode has to skip them itself. Peekaboot's and the excluded prefixes
     * need no entry, since the server never names a trace on them.
     */
    private List<String> swaggerUisOwnPathPrefixes(HttpServletRequest request) {
        return Stream.of(swaggerUiPrefix, apiDocsPath)
                .map(path -> request.getContextPath() + paths.belowDispatcherServlet(path))
                .toList();
    }

    private boolean isSwaggerUi(HttpServletRequest request) {
        String path = paths.pathWithinDispatcherServlet(PeekabootPaths.pathWithinApplication(request));
        return path != null && path.startsWith(swaggerUiPrefix);
    }
}
