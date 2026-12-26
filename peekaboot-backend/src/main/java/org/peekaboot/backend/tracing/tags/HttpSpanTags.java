package org.peekaboot.backend.tracing.tags;

import io.micrometer.tracing.Span;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Reads an HTTP span's method, route, path and status whichever convention named its tags.
 *
 * <p>Three naming schemes reach the store. Spring Boot's default server-request observation
 * ({@code DefaultServerRequestObservationConvention}) tags {@code method}, {@code status},
 * {@code uri} - the matched route pattern, {@code /users/{id}} - and {@code http.url}, which
 * despite its name is the request URI, so it is the path to show and {@code uri} only the
 * fallback. The current OpenTelemetry semantic conventions (Spring 7's opt-in server
 * convention, and most client instrumentations) tag {@code http.request.method},
 * {@code url.path} and {@code http.response.status_code}; their superseded spelling is
 * {@code http.method}, {@code http.target} and {@code http.status_code}. The OpenTelemetry
 * names are more specific than Spring's, so they win where a span carries both.
 */
public final class HttpSpanTags {

    /** The lowest status that reports the caller's mistake. */
    public static final int CLIENT_ERROR_FLOOR = 400;

    private static final String[] METHOD_KEYS = {"http.request.method", "http.method", "method"};
    private static final String[] FULL_URL_KEYS = {"url.full", "http.url"};
    private static final String[] PATH_KEYS = {"url.path", "http.target", "http.url", "uri"};
    private static final String[] STATUS_KEYS = {"http.response.status_code", "http.status_code", "status"};
    private static final String[] ROUTE_KEYS = {"http.route", "uri"};
    private static final int SERVER_ERROR_FLOOR = 500;
    private static final int SERVER_ERROR_CEILING = 599;

    private HttpSpanTags() {}

    public static String method(Map<String, String> tags) {
        return Tags.first(tags, METHOD_KEYS);
    }

    /**
     * The matched route pattern, such as {@code /persons/{id}}. Spring's convention writes a placeholder
     * word ({@code UNKNOWN}, {@code NOT_FOUND}, {@code REDIRECTION}, {@code root}) where no pattern matched.
     */
    public static String route(Map<String, String> tags) {
        String value = Tags.first(tags, ROUTE_KEYS);
        return value != null && value.startsWith("/") ? value : null;
    }

    /** The URL a client span called, query included. On a server span {@code http.url} is only the path. */
    public static String fullUrl(Map<String, String> tags) {
        return Tags.first(tags, FULL_URL_KEYS);
    }

    /** The request path, without scheme, authority or query string whichever tag supplied it. */
    public static String path(Map<String, String> tags) {
        String value = Tags.first(tags, PATH_KEYS);
        return value == null ? null : pathOf(value);
    }

    public static Integer statusCode(Map<String, String> tags) {
        String value = Tags.first(tags, STATUS_KEYS);
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Only a server span's own answer counts. A client span's 5xx is a downstream failure the application may have handled. */
    public static boolean isServerError(Span.Kind kind, Map<String, String> tags) {
        Integer status = serverStatus(kind, tags);
        return status != null && status >= SERVER_ERROR_FLOOR && status <= SERVER_ERROR_CEILING;
    }

    /** A server span's 4xx status, empty for any other span or status, so one read gives both the check and the value. */
    public static OptionalInt clientErrorStatus(Span.Kind kind, Map<String, String> tags) {
        Integer status = serverStatus(kind, tags);
        return status != null && status >= CLIENT_ERROR_FLOOR && status < SERVER_ERROR_FLOOR
                ? OptionalInt.of(status)
                : OptionalInt.empty();
    }

    /**
     * Whether the span carries HTTP tags at all: any {@code http.*} key, or Spring's
     * unprefixed {@code method} together with {@code uri} - the pair no other Spring
     * convention emits, which keeps an RPC span's bare {@code method} from counting.
     */
    public static boolean describesHttpRequest(Map<String, String> tags) {
        return tags != null
                && (Tags.anyKeyStartsWith(tags, "http.") || (tags.containsKey("method") && tags.containsKey("uri")));
    }

    private static Integer serverStatus(Span.Kind kind, Map<String, String> tags) {
        return kind == Span.Kind.SERVER && tags != null ? statusCode(tags) : null;
    }

    private static String pathOf(String urlOrPath) {
        String path = urlOrPath;
        int schemeEnd = path.indexOf("://");
        if (schemeEnd >= 0) {
            int pathStart = path.indexOf('/', schemeEnd + 3);
            path = pathStart < 0 ? "/" : path.substring(pathStart);
        }
        int queryStart = path.indexOf('?');
        return queryStart < 0 ? path : path.substring(0, queryStart);
    }
}
