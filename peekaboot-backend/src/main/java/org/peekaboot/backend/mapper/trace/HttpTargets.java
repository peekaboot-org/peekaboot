package org.peekaboot.backend.mapper.trace;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.trace.call.Attributed;
import org.peekaboot.backend.domain.trace.call.HttpTarget;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.tags.HttpSpanTags;

/** Reads what an HTTP client span called from its tags. */
final class HttpTargets {

    private HttpTargets() {}

    /** Null where the span carries nothing usable, so no target is built. */
    static @Nullable HttpTarget of(Map<String, String> tags, MaskingEngine masking) {
        String method = HttpSpanTags.method(tags);
        String url = HttpSpanTags.fullUrl(tags);
        Location location = url == null ? Location.NONE : location(url, masking);
        if (method == null && location.isEmpty()) {
            return null;
        }
        return new HttpTarget(
                fromSpan(method),
                fromSpan(location.baseUrl()),
                fromSpan(location.path()),
                location.query().isEmpty() ? null : Attributed.fromSpan(location.query()));
    }

    private static <T> @Nullable Attributed<T> fromSpan(@Nullable T value) {
        return value == null ? null : Attributed.fromSpan(value);
    }

    /** Split from the URL masked as its tag is, so no part shows what the tag hides. */
    private static Location location(String url, MaskingEngine masking) {
        URI uri;
        try {
            uri = new URI(masking.maskValue(url));
        } catch (URISyntaxException notAUrl) {
            return Location.NONE;
        }
        String authority = uri.getRawAuthority();
        String path = uri.getRawPath();
        if (authority == null && (path == null || !path.startsWith("/"))) {
            return Location.NONE;
        }
        String baseUrl = authority == null || uri.getScheme() == null
                ? null
                : uri.getScheme() + "://" + withoutUserinfo(authority);
        if (authority != null && path.isEmpty()) {
            path = "/";
        }
        return new Location(baseUrl, path, query(uri.getRawQuery(), masking));
    }

    /** The userinfo may hold a password, and the call's target is where it went, not who it was as. */
    private static String withoutUserinfo(String authority) {
        return authority.substring(authority.lastIndexOf('@') + 1);
    }

    private static List<HttpTarget.Parameter> query(@Nullable String rawQuery, MaskingEngine masking) {
        List<HttpTarget.Parameter> parameters = new ArrayList<>();
        masking.maskQueryString(rawQuery, (rawKey, decoded) -> {
            // URI has already rejected a malformed escape, so decoded is never null here.
            if (decoded != null && !rawKey.isBlank()) {
                parameters.add(new HttpTarget.Parameter(masking.maskValue(decoded.key()), decoded.maskedValue()));
            }
        });
        return parameters;
    }

    private record Location(
            @Nullable String baseUrl, @Nullable String path, List<HttpTarget.Parameter> query) {

        static final Location NONE = new Location(null, null, List.of());

        boolean isEmpty() {
            return baseUrl == null && path == null && query.isEmpty();
        }
    }
}
