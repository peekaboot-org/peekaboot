package org.peekaboot.backend.tracing.tags;

import io.micrometer.common.KeyValue;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.filter.ServerHttpObservationFilter;

/**
 * The marker {@code TracingHandlerInterceptor} puts on the server observation of a request Spring's
 * static resource handler serves, and the rule every reader of it applies once the status is known:
 * a successful answer leaves no trace, an error status or a failure stays without the marker.
 */
public final class StaticResourceMarker {

    /** High-cardinality key whose presence marks the request; never a metric dimension. */
    public static final String TAG_KEY = "peekaboot.static-resource";

    private StaticResourceMarker() {}

    /** A no-op for a request {@link ServerHttpObservationFilter} does not observe. */
    public static void mark(HttpServletRequest request) {
        ServerHttpObservationFilter.findObservationContext(request)
                .ifPresent(server -> server.addHighCardinalityKeyValue(KeyValue.of(TAG_KEY, "true")));
    }

    /**
     * Whether a request that answered {@code status} leaves no trace, read while it is still being
     * served. It must hold wherever {@link #leavesNoTrace(Map, boolean)} later holds for the same
     * request: a request captured for a span that is then dropped stays behind without a root.
     *
     * @param failed whether the request threw, which fails its server span whatever status was flushed
     */
    public static boolean leavesNoTrace(HttpServletRequest request, int status, boolean failed) {
        return ServerHttpObservationFilter.findObservationContext(request)
                        .map(server -> server.getHighCardinalityKeyValue(TAG_KEY) != null)
                        .orElse(false)
                && !failed
                && isSuccessful(status);
    }

    /**
     * Whether the server span carrying {@code tags} leaves no trace; one without a status stays.
     *
     * @param failed whether the span ended in error: the container logs the failure after the span
     *     ends, and that line would rebuild a dropped trace without a root
     */
    public static boolean leavesNoTrace(Map<String, String> tags, boolean failed) {
        Integer status = HttpSpanTags.statusCode(tags);
        return tags.containsKey(TAG_KEY) && !failed && status != null && isSuccessful(status);
    }

    /** Below 400, a 304 included: a missing asset's 404 and every failure stay traced. */
    private static boolean isSuccessful(int status) {
        return status < HttpSpanTags.CLIENT_ERROR_FLOOR;
    }
}
