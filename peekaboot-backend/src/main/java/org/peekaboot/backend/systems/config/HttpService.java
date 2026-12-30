package org.peekaboot.backend.systems.config;

import java.util.List;

/**
 * An HTTP system named by a URL-valued configuration key.
 *
 * @param baseUrl scheme, host and port, masked; the path stays in {@code pathSegments}, which only matching reads
 * @param port the explicit port, or the scheme's default
 */
public record HttpService(
        String configKey, String scheme, String host, int port, List<String> pathSegments, String baseUrl) {

    public HttpService {
        pathSegments = List.copyOf(pathSegments);
    }
}
