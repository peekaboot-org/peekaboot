package org.peekaboot.backend.security;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** Keeps the sign-in round trip from becoming an open redirect. */
final class DashboardReturnPath {

    private DashboardReturnPath() {}

    /**
     * The candidate itself when it is a path under the dashboard's base that a redirect cannot turn
     * into another site or another place, else {@code null}.
     */
    static @Nullable String within(String basePath, @Nullable String candidate) {
        String prefix = basePath + "/";
        if (candidate == null || !candidate.startsWith(prefix) || hasUnsafeSyntax(candidate)) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(candidate);
        } catch (URISyntaxException e) {
            return null;
        }
        if (uri.getRawFragment() != null) {
            return null;
        }
        String normalized = uri.normalize().getRawPath();
        return normalized != null && normalized.startsWith(prefix) ? candidate : null;
    }

    // Printable ASCII only, since Tomcat drops a Location header it cannot encode and redirects nowhere.
    // Tomcat strips path parameters before normalising, so "..;" would climb out of the base.
    // Encoded dots are refused outright because a browser or proxy may decode them into a traversal.
    private static boolean hasUnsafeSyntax(String candidate) {
        return candidate.chars().anyMatch(c -> c <= 0x20 || c >= 0x7f || c == '\\' || c == ';')
                || candidate.toLowerCase(Locale.ROOT).contains("%2e")
                || candidate.contains("//");
    }
}
