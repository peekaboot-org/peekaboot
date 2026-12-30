package org.peekaboot.backend.systems.config;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.peekaboot.backend.masking.MaskingEngine;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;

/** Finds the configuration keys whose value is an http(s) URL: the HTTP services the app is set up to call. */
public final class HttpServiceKeys {

    private static final List<String> SKIPPED_PREFIXES = List.of("peekaboot.", "server.", "management.", "logging.");

    // Their keys are not the configuration's own: java.vendor.url and HTTP_PROXY-style variables are no services.
    private static final Set<String> SKIPPED_SOURCES = Set.of(
            StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);

    private HttpServiceKeys() {}

    /** The services sorted by key. Every URL is masked and carries no userinfo and no query. */
    public static List<HttpService> read(ConfigurableEnvironment env, MaskingEngine masking) {
        Set<String> names = new TreeSet<>();
        for (PropertySource<?> source : env.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> enumerable
                    && !SKIPPED_SOURCES.contains(source.getName())) {
                for (String name : enumerable.getPropertyNames()) {
                    if (SKIPPED_PREFIXES.stream().noneMatch(name::startsWith)) {
                        names.add(name);
                    }
                }
            }
        }
        return names.stream()
                .map(name -> service(env, masking, name))
                .filter(Objects::nonNull)
                .toList();
    }

    private static HttpService service(ConfigurableEnvironment env, MaskingEngine masking, String name) {
        String resolved;
        try {
            resolved = env.getProperty(name);
        } catch (IllegalArgumentException unresolvablePlaceholder) {
            return null;
        }
        if (resolved == null) {
            return null;
        }
        String masked = masking.maskProperty(name, resolved, false);
        return HttpUrl.parse(masked)
                .map(url -> new HttpService(name, url.scheme(), url.host(), url.port(), url.segments(), url.baseUrl()))
                .orElse(null);
    }
}
