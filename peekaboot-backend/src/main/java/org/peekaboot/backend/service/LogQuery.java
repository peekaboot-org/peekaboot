package org.peekaboot.backend.service;

import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.log.LogSearchParameters;
import org.peekaboot.backend.domain.trace.TraceLog;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.problem.RequestParameters;
import org.peekaboot.backend.tracing.event.LogCapturedEvent;

/**
 * A log search request, every parameter read and checked.
 *
 * @param level the lowest level kept; null keeps every level
 * @param text {@code q} in lower case; null matches every line
 * @param loggerPrefix kept where the logger's name starts with it, as written
 * @param traceId the one trace searched; null searches every trace and the untraced logs
 * @param traced {@code true} keeps lines inside a trace, {@code false} the others; null keeps both
 * @param cursor the position the previous page handed out; null for the first page
 */
record LogQuery(
        @Nullable LogLevel level,
        @Nullable String text,
        @Nullable String loggerPrefix,
        @Nullable String traceId,
        @Nullable Boolean traced,
        TimeWindow window,
        int limit,
        Cursors.@Nullable Issued<Long> cursor) {

    static LogQuery of(LogSearchParameters parameters) {
        String level = RequestParameters.text(parameters.level());
        String text = RequestParameters.text(parameters.q());
        String traceId = RequestParameters.text(parameters.traceId());
        if (traceId != null && RequestParameters.text(parameters.traced()) != null) {
            throw ApiProblemException.badParameter(
                    "traced",
                    "traced cannot be sent with traceId, whose lines are all inside one trace. Send one of them.");
        }
        return new LogQuery(
                level == null ? null : RequestParameters.enumValue("level", LogLevel.class, level),
                text == null ? null : text.toLowerCase(Locale.ROOT),
                RequestParameters.text(parameters.logger()),
                traceId,
                RequestParameters.trueOrFalse("traced", parameters.traced()),
                TimeWindow.of(parameters.since(), parameters.until()),
                PageLimit.of(parameters.limit()),
                Cursors.log(parameters.cursor()));
    }

    /** The line the previous page's {@code next} named, by its sequence; refuses one another numbering handed out. */
    @Nullable
    Long beforeIn(long numbering) {
        return cursor == null ? null : cursor.under(numbering);
    }

    /**
     * The filters that read a captured line as it is stored, before anything is mapped or masked.
     * {@code before} is the position {@link #beforeIn} answered, null on the first page.
     */
    boolean admits(LogCapturedEvent log, @Nullable Long before) {
        return isAtLeastLevel(log) && isFromLogger(log) && window.contains(log.timestamp()) && isBefore(log, before);
    }

    /** {@code q} against what the response shows, the masked message and stack trace, so it never finds what masking hides. */
    boolean matchesText(TraceLog log) {
        return text == null || contains(log.message()) || contains(log.stackTrace());
    }

    private boolean isAtLeastLevel(LogCapturedEvent log) {
        return level == null || isAtLeast(LogLevel.of(log.level()), level);
    }

    private static boolean isAtLeast(@Nullable LogLevel captured, LogLevel lowest) {
        return captured != null && captured.compareTo(lowest) >= 0;
    }

    private boolean isFromLogger(LogCapturedEvent log) {
        return loggerPrefix == null || log.logger().startsWith(loggerPrefix);
    }

    private static boolean isBefore(LogCapturedEvent log, @Nullable Long before) {
        return before == null || log.sequence() < before;
    }

    /** A literal substring in any case: {@code q} is no pattern, so {@code (} and {@code *} match themselves. */
    private boolean contains(@Nullable String shown) {
        return shown != null && shown.toLowerCase(Locale.ROOT).contains(text);
    }
}
