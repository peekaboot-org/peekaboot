package org.peekaboot.backend.tracing.event;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A finished request. {@code peerAddress} is the connection's address where it is loopback or private, and
 * {@code forwardedFor} the {@code X-Forwarded-For} chain where that header is unmasked. A line written before the
 * two existed has neither.
 */
public record RequestCompletedEvent(
        String traceId,
        String method,
        String path,
        String queryString,
        Map<String, String> requestHeaders,
        String controllerClass,
        String controllerMethod,
        Map<String, List<String>> queryParams,
        Map<String, List<String>> formParams,
        int status,
        Map<String, String> responseHeaders,
        @Nullable String peerAddress,
        List<String> forwardedFor) {

    public RequestCompletedEvent {
        forwardedFor = forwardedFor == null ? List.of() : List.copyOf(forwardedFor);
    }
}
