package org.peekaboot.backend.systems.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Finds which configured HTTP service an outgoing call belongs to. */
public final class HttpServiceMatcher {

    private static final List<String> NAME_SUFFIXES = List.of("url", "uri", "base-url", "endpoint", "host");

    private final List<HttpService> services;

    /** Keys are tried in name order, so two keys with one URL give the calls to the first. */
    public HttpServiceMatcher(List<HttpService> services) {
        this.services = services.stream()
                .sorted(Comparator.comparing(HttpService::configKey))
                .toList();
    }

    /** The service with the same origin whose path is the longest run of whole segments opening the call's path. */
    public Optional<HttpService> match(String maskedUrl) {
        Optional<HttpUrl> call = HttpUrl.parse(maskedUrl);
        if (call.isEmpty()) {
            return Optional.empty();
        }
        HttpUrl url = call.get();
        HttpService best = null;
        for (HttpService service : services) {
            boolean sameOrigin = service.scheme().equals(url.scheme())
                    && service.host().equalsIgnoreCase(url.host())
                    && service.port() == url.port();
            boolean pathOpensCall = url.segments().size()
                            >= service.pathSegments().size()
                    && url.segments().subList(0, service.pathSegments().size()).equals(service.pathSegments());
            if (sameOrigin
                    && pathOpensCall
                    && (best == null
                            || service.pathSegments().size()
                                    > best.pathSegments().size())) {
                best = service;
            }
        }
        return Optional.ofNullable(best);
    }

    /** {@code scheme://host:port} with the default port written out, or null where the URL names no http(s) host. */
    public static @Nullable String origin(String maskedUrl) {
        return HttpUrl.parse(maskedUrl)
                .map(url -> url.scheme() + "://" + url.host().toLowerCase(Locale.ROOT) + ":" + url.port())
                .orElse(null);
    }

    /** {@code host}, or {@code host:port} where the port is not the scheme's default; null where the URL names no host. */
    public static @Nullable String hostLabel(String maskedUrl) {
        return HttpUrl.parse(maskedUrl)
                .map(url -> url.port() == ("https".equals(url.scheme()) ? 443 : 80)
                        ? url.host().toLowerCase(Locale.ROOT)
                        : url.host().toLowerCase(Locale.ROOT) + ":" + url.port())
                .orElse(null);
    }

    /**
     * The last segment of the key that is left after dropping trailing {@code url}-like segments and a leading
     * {@code app}, kebab-cased. The whole key where nothing is left.
     */
    public static String serviceName(String configKey) {
        List<String> segments = new ArrayList<>(List.of(configKey.split("\\.")).stream()
                .map(HttpServiceMatcher::kebab)
                .toList());
        while (!segments.isEmpty() && NAME_SUFFIXES.contains(segments.getLast())) {
            segments.removeLast();
        }
        if (!segments.isEmpty() && "app".equals(segments.getFirst())) {
            segments.removeFirst();
        }
        return segments.isEmpty() ? configKey : segments.getLast();
    }

    private static String kebab(String segment) {
        return segment.replaceAll("([a-z0-9])([A-Z])", "$1-$2")
                .replace('_', '-')
                .toLowerCase(Locale.ROOT);
    }
}
