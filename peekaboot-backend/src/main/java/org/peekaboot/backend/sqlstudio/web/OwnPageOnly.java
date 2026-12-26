package org.peekaboot.backend.sqlstudio.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.problem.ApiProblem;
import org.peekaboot.backend.problem.Problem;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

/**
 * Admits a request to SQL Studio's controllers ({@link OwnPageController}) only at the dashboard's own path, with
 * {@link #HEADER} and from the dashboard's own origin. It does not tell which page of that origin asks. A page of
 * another site, or of another port on this machine, could otherwise run SQL through the browser of a signed-in user,
 * and whatever guards the dashboard's path may not guard another.
 *
 * <p>Another origin cannot send the header without asking first. That a request comes from the same origin is the
 * browser's word. That is {@code Sec-Fetch-Site}, which a browser leaves out on plain HTTP to
 * another host than this machine, and then an {@code Origin} that matches {@code Host}. Browsers send no
 * {@code Origin} with a GET of the same origin, so a GET, which runs nothing, passes without one.
 */
public final class OwnPageOnly {

    public static final String HEADER = "X-Peekaboot-Sql-Studio";

    private static final String HEADER_VALUE = "1";

    private static final Problem NOT_JSON =
            ApiProblem.of(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Send the request body as application/json.");

    private final PeekabootPaths paths;

    public OwnPageOnly(PeekabootPaths paths) {
        this.paths = paths;
    }

    /** Why {@code request} is turned away, null where it may proceed. Reads its headers and path alone. */
    @Nullable
    Problem refusalOf(HttpServletRequest request) {
        boolean readsOnly = isReadOnly(request);
        if (!paths.isDashboardRequest(request)
                || !HEADER_VALUE.equals(request.getHeader(HEADER))
                || !isSameOrigin(request, readsOnly)) {
            return SqlStudioProblem.NOT_FROM_THE_DASHBOARD;
        }
        return readsOnly || isJson(request.getContentType()) ? null : NOT_JSON;
    }

    private static boolean isReadOnly(HttpServletRequest request) {
        String method = request.getMethod();
        return HttpMethod.GET.matches(method) || HttpMethod.HEAD.matches(method);
    }

    private static boolean isSameOrigin(HttpServletRequest request, boolean readsOnly) {
        String site = request.getHeader("Sec-Fetch-Site");
        if (site != null) {
            return "same-origin".equals(site);
        }
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        return origin == null ? readsOnly : names(origin, request.getHeader(HttpHeaders.HOST));
    }

    /** By host and port alone: behind a proxy that ends TLS the scheme differs from the one received. */
    private static boolean names(String origin, @Nullable String host) {
        String page = origin.toLowerCase(Locale.ROOT);
        return host != null
                && (isAt(page, "http://", ":80", host.toLowerCase(Locale.ROOT))
                        || isAt(page, "https://", ":443", host.toLowerCase(Locale.ROOT)));
    }

    private static boolean isAt(String page, String scheme, String defaultPort, String host) {
        return page.startsWith(scheme)
                && without(defaultPort, page.substring(scheme.length())).equals(without(defaultPort, host));
    }

    private static String without(String defaultPort, String authority) {
        return authority.endsWith(defaultPort)
                ? authority.substring(0, authority.length() - defaultPort.length())
                : authority;
    }

    /** Asked here, because a converter of the application may read other types, and those another site may send. */
    private static boolean isJson(@Nullable String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            return MediaType.parseMediaType(contentType).equalsTypeAndSubtype(MediaType.APPLICATION_JSON);
        } catch (InvalidMediaTypeException e) {
            return false;
        }
    }
}
