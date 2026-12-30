package org.peekaboot.backend.systems.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The parts of an absolute http(s) URL that name a system, read from an already masked text. */
record HttpUrl(String scheme, String host, int port, boolean explicitPort, List<String> segments) {

    /**
     * Empty for anything that is not an absolute http(s) URL with a host, and for a path still holding {@code @}:
     * the masking gap shape {@code http://user:12345/x@host/path} parses as host {@code user}, and a name taken
     * from it would show what masking should have hidden.
     */
    static Optional<HttpUrl> parse(String maskedUrl) {
        String beforeQuery = maskedUrl.split("[?#]", 2)[0];
        try {
            URI uri = new URI(beforeQuery);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return Optional.empty();
            }
            Authority authority = Authority.of(uri);
            if (authority == null) {
                return Optional.empty();
            }
            String rawPath = uri.getRawPath() == null ? "" : uri.getRawPath();
            if (rawPath.contains("@")) {
                return Optional.empty();
            }
            int port = authority.port() != -1 ? authority.port() : "https".equals(scheme) ? 443 : 80;
            List<String> segments = Arrays.stream(rawPath.split("/"))
                    .filter(segment -> !segment.isEmpty())
                    .toList();
            return Optional.of(new HttpUrl(scheme, authority.host(), port, authority.port() != -1, segments));
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    /** The host and port of a URL, userinfo dropped. */
    private record Authority(String host, int port) {

        private static final Pattern HOST_NAME = Pattern.compile("[A-Za-z0-9._-]+");
        private static final Pattern PORT = Pattern.compile("\\d{1,5}");

        static @Nullable Authority of(URI uri) {
            if (uri.getHost() != null) {
                return new Authority(uri.getHost(), uri.getPort());
            }
            // java.net.URI leaves a host with an underscore, such as a Compose service name, without a host
            String rawAuthority = uri.getRawAuthority();
            if (rawAuthority == null) {
                return null;
            }
            String hostAndPort = rawAuthority.substring(rawAuthority.lastIndexOf('@') + 1);
            int colon = hostAndPort.lastIndexOf(':');
            String host = colon < 0 ? hostAndPort : hostAndPort.substring(0, colon);
            String port = colon < 0 ? "" : hostAndPort.substring(colon + 1);
            if (!HOST_NAME.matcher(host).matches()
                    || (!port.isEmpty() && !PORT.matcher(port).matches())) {
                return null;
            }
            return new Authority(host, port.isEmpty() ? -1 : Integer.parseInt(port));
        }
    }

    /** Scheme, host and port. The path stays out, since it can hold a token, as a webhook URL's does. */
    String baseUrl() {
        return scheme + "://" + host + (explicitPort ? ":" + port : "");
    }
}
