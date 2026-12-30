package org.peekaboot.backend.mapper.trace;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.HttpSpanTags;

/**
 * What a span row reads: the span's name, with an HTTP request's method in upper case and its route, and a data
 * store command with the store it ran on. The name itself stays on the span.
 */
public final class SpanLabels {

    private static final String SEPARATOR = " · ";
    private static final Set<String> METHODS =
            Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE", "CONNECT");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final MaskingEngine maskingEngine;

    public SpanLabels(MaskingEngine maskingEngine) {
        this.maskingEngine = maskingEngine;
    }

    public String of(SpanData span, CallType type) {
        Map<String, String> tags = span.tags() == null ? Map.of() : span.tags();
        return switch (type) {
            case INCOMING, OUTGOING ->
                HttpSpanTags.describesHttpRequest(tags) ? httpLabel(span, type, tags) : span.name();
            case DATA_STORE -> storeLabel(span.name(), tags);
            default -> span.name();
        };
    }

    private String httpLabel(SpanData span, CallType type, Map<String, String> tags) {
        String method = HttpSpanTags.method(tags);
        if (method == null) {
            method = methodOfName(span.name());
        }
        if (method == null) {
            return span.name();
        }
        String label = "http " + method.toUpperCase(Locale.ROOT);
        return type == CallType.INCOMING ? label + incomingTarget(tags) : label;
    }

    private String incomingTarget(Map<String, String> tags) {
        String route = HttpSpanTags.route(tags);
        if (route != null) {
            return " " + route;
        }
        String path = HttpSpanTags.path(tags);
        return path == null ? "" : " " + maskingEngine.maskValue(path);
    }

    private static @Nullable String methodOfName(String name) {
        String[] words = WHITESPACE.split(name.trim(), -1);
        String word = "http".equalsIgnoreCase(words[0]) && words.length > 1 ? words[1] : words[0];
        String method = word.toUpperCase(Locale.ROOT);
        return METHODS.contains(method) ? method : null;
    }

    private static String storeLabel(String name, Map<String, String> tags) {
        String system = DbSpans.systemTag(tags);
        return system == null ? name : name + SEPARATOR + SystemNames.displayName(system);
    }
}
