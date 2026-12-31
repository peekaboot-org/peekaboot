package org.peekaboot.backend.tracing.capture;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.config.ContainerRequests;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.masking.MaskingEngine.DecodedPair;
import org.peekaboot.backend.text.CountFormat;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

/**
 * A finished request as a trace carries it. A value is capped and then masked. A name is judged
 * in full, so a sensitive word past the cut still masks the value, and is stored capped.
 */
final class RequestDetails {

    /** A key sent in both the query string and the body lists its query values and is absent from {@code form}. */
    private record Parameters(Map<String, List<String>> query, Map<String, List<String>> form) {}

    /**
     * Holds a Content-Security-Policy or a Referer whole. The masking patterns run on the
     * request thread, so this bounds what they see of a value.
     */
    static final int MAX_VALUE_LENGTH = 4_096;

    private static final String FORWARDED_FOR = "X-Forwarded-For";

    private final MaskingEngine maskingEngine;
    private final Set<String> maskedRequestHeaders = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    RequestDetails(MaskingEngine maskingEngine, Collection<String> maskedRequestHeaders) {
        this.maskingEngine = maskingEngine;
        this.maskedRequestHeaders.addAll(maskedRequestHeaders);
    }

    /** The status is passed in: after a handler threw, the response does not carry it yet. */
    RequestCompletedEvent event(ParameterReads request, HttpServletResponse response, String traceId, int status) {
        Map<String, String> requestHeaders = requestHeaders(request);
        Map<String, String> responseHeaders = responseHeaders(response);
        Map<String, List<String>> queryParameters = new HashMap<>();
        String queryString = maskingEngine.maskQueryString(request.getQueryString(), (rawKey, decoded) -> {
            if (!rawKey.isBlank()) {
                addQueryParameter(queryParameters, rawKey, decoded);
            }
        });
        Parameters parameters = parameters(request, queryParameters);

        String controllerClass = null;
        String controllerMethod = null;
        Object handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        if (handler instanceof HandlerMethod handlerMethod) {
            controllerClass = handlerMethod.getBeanType().getName();
            controllerMethod = handlerMethod.getMethod().getName();
        }

        return new RequestCompletedEvent(
                traceId,
                request.getMethod(),
                request.getRequestURI(),
                queryString,
                requestHeaders,
                controllerClass,
                controllerMethod,
                parameters.query(),
                parameters.form(),
                status,
                responseHeaders,
                peerAddress(request),
                forwardedFor(requestHeaders));
    }

    /**
     * The address of the connection, kept only where it is loopback or private. A forward-headers strategy makes the
     * request answer with the end user's address instead, which is recorded nowhere: the connection's own address
     * is read beneath Spring's filter and Tomcat's RemoteIpValve.
     */
    private @Nullable String peerAddress(HttpServletRequest request) {
        InetAddress peer = literal(ContainerRequests.peerAddress(request, maskedRequestHeaders::contains));
        return peer != null && isLoopbackOrPrivate(peer) ? hostAddress(peer) : null;
    }

    /** Read from the captured headers, where a masked value is no address, so a masked header yields nothing. */
    private static List<String> forwardedFor(Map<String, String> capturedHeaders) {
        return capturedHeaders.entrySet().stream()
                .filter(header -> FORWARDED_FOR.equalsIgnoreCase(header.getKey()))
                .map(Map.Entry::getValue)
                .flatMap(chain -> Stream.of(chain.split(",")))
                .map(entry -> literal(entry.trim()))
                .filter(address -> address != null)
                .map(RequestDetails::hostAddress)
                .toList();
    }

    /** The text of an address without the interface name a scoped IPv6 literal carries, which names this host. */
    private static String hostAddress(InetAddress address) {
        try {
            return InetAddress.getByAddress(address.getAddress()).getHostAddress();
        } catch (UnknownHostException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** A name is no address here, and is never resolved. */
    private static @Nullable InetAddress literal(@Nullable String text) {
        if (text == null) {
            return null;
        }
        try {
            return InetAddress.ofLiteral(text);
        } catch (IllegalArgumentException notAnAddress) {
            return null;
        }
    }

    private static boolean isLoopbackOrPrivate(InetAddress address) {
        if (address.isLoopbackAddress() || address.isLinkLocalAddress()) {
            return true;
        }
        // IPv6 unique-local fc00::/7; isSiteLocalAddress means the deprecated fec0::/10 there
        return address instanceof Inet4Address
                ? address.isSiteLocalAddress()
                : (address.getAddress()[0] & 0xFE) == 0xFC;
    }

    private Map<String, String> requestHeaders(HttpServletRequest request) {
        Map<String, String> headers = new HashMap<>();
        Collections.list(request.getHeaderNames()).forEach(name -> {
            String value = cappedHeader(Collections.list(request.getHeaders(name)));
            headers.put(
                    capped(name),
                    maskedRequestHeaders.contains(name) ? MaskingEngine.MASK_LITERAL : maskingEngine.mask(name, value));
        });
        return headers;
    }

    /** A header sent more than once (Set-Cookie, typically) is captured as one comma-joined value. */
    private Map<String, String> responseHeaders(HttpServletResponse response) {
        Map<String, String> headers = new HashMap<>();
        response.getHeaderNames()
                .forEach(name ->
                        headers.put(capped(name), maskingEngine.mask(name, cappedHeader(response.getHeaders(name)))));
        return headers;
    }

    /**
     * The container parses a form body on the first read of a parameter, so the body's
     * parameters are read only when the application read them. Query parameters come from the
     * query string, which costs no container call.
     */
    private Parameters parameters(ParameterReads request, Map<String, List<String>> query) {
        Map<String, List<String>> form = request.parametersRead() ? formParameters(request, query.keySet()) : Map.of();
        return new Parameters(query, form);
    }

    private void addQueryParameter(Map<String, List<String>> parameters, String rawKey, @Nullable DecodedPair decoded) {
        String key;
        String value;
        if (decoded == null) {
            // cannot be judged, so its value is masked under its raw key
            key = capped(rawKey);
            value = MaskingEngine.MASK_LITERAL;
        } else if (decoded.key().length() <= MAX_VALUE_LENGTH && decoded.value().length() <= MAX_VALUE_LENGTH) {
            key = decoded.key();
            value = decoded.maskedValue();
        } else {
            key = capped(decoded.key());
            value = maskingEngine.mask(decoded.key(), capped(decoded.value()));
        }
        parameters.computeIfAbsent(key, absent -> new ArrayList<>()).add(value);
    }

    /**
     * getParameterMap() merges query-string and body parameters (form-encoded and multipart
     * alike); a parameter the query string does not carry came from the body.
     */
    private Map<String, List<String>> formParameters(HttpServletRequest request, Set<String> queryKeys) {
        Map<String, List<String>> parameters = new HashMap<>();
        request.getParameterMap().forEach((name, values) -> {
            String key = capped(name);
            if (values == null || values.length == 0 || queryKeys.contains(key)) {
                return;
            }
            List<String> maskedValues = Arrays.stream(values)
                    .map(v -> maskingEngine.mask(name, capped(v)))
                    .toList();
            parameters.put(key, maskedValues);
        });
        return parameters;
    }

    /** A repeated header is captured as one value, so its values are joined before the cut. */
    private static String cappedHeader(Iterable<String> values) {
        return capped(String.join(", ", values));
    }

    /**
     * A cut inside a token would show the head of a credential no pattern recognises any more.
     * So the text ends before its last whitespace within the limit, and is dropped whole
     * where it has none.
     */
    private static String capped(String text) {
        if (text == null || text.length() <= MAX_VALUE_LENGTH) {
            return text;
        }
        int end = MAX_VALUE_LENGTH;
        while (end > 0 && !Character.isWhitespace(text.charAt(end))) {
            end--;
        }
        return text.substring(0, end) + "... " + CountFormat.of(text.length() - end, "character") + " omitted";
    }
}
