package org.peekaboot.backend.mapper.trace;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.domain.trace.SqlStatement;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.event.CapturedText;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.MaskedQueryTextTag;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;

/**
 * Builds the statement a query span carries, for the span tree ({@link TraceTreeMapper}) and
 * the Queries tab ({@link QueryExtractor}) alike, so a query reads the same in both. The raw
 * SQL is formatted before it is masked, so masking sees the values it sees in the raw text;
 * each bind parameter is masked the way the SQL is, by value pattern only.
 */
final class SqlStatements {

    private static final TypeReference<List<List<String>>> PARAMETER_SETS = new TypeReference<>() {};

    private final MaskingEngine maskingEngine;
    private final SqlFormatter sqlFormatter;

    /** {@code sqlFormatter} is {@link SqlFormatter#NONE} where none is available. */
    SqlStatements(MaskingEngine maskingEngine, SqlFormatter sqlFormatter) {
        this.maskingEngine = maskingEngine;
        this.sqlFormatter = sqlFormatter;
    }

    /** The statement {@code span} carries; null for a span that is no query or recorded no SQL. */
    SqlStatement of(SpanData span) {
        String sql = sqlOf(span);
        if (sql == null) {
            return null;
        }
        return new SqlStatement(
                maskingEngine.maskValue(sql),
                maskingEngine.maskValue(formatted(sql)),
                maskedParameters(span.tags()),
                omittedParameterSets(span.tags()),
                isIncomplete(span));
    }

    /** {@link #of} without the layout and the parameters, for a reader of the masked text alone. */
    SqlStatement textOnly(SpanData span) {
        String sql = sqlOf(span);
        return sql == null
                ? null
                : new SqlStatement(maskingEngine.maskValue(sql), null, List.of(), 0, isIncomplete(span));
    }

    private static @Nullable String sqlOf(SpanData span) {
        return DbSpans.isDatabaseCall(span) ? DbSpans.sql(span) : null;
    }

    private @Nullable String formatted(String sql) {
        try {
            return sqlFormatter.format(sql);
        } catch (RuntimeException e) {
            // a formatter that chokes on odd SQL must not cost the trace its query
            return null;
        }
    }

    /** The masker tags what it could not read, and the store's cap leaves a note in each text it cut instead. */
    private static boolean isIncomplete(SpanData span) {
        return MaskedQueryTextTag.isMaskedToTheEnd(span.tags())
                || DbSpans.statements(span).stream().anyMatch(CapturedText::isCut);
    }

    private static int omittedParameterSets(Map<String, String> tags) {
        String count = tags == null ? null : tags.get(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG);
        if (count == null) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(count));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private List<List<String>> maskedParameters(Map<String, String> tags) {
        String json = tags == null ? null : tags.get(QueryParameterTags.PARAMETERS_TAG);
        if (json == null) {
            return List.of();
        }
        List<List<String>> sets;
        try {
            sets = PeekabootJson.MAPPER.readValue(json, PARAMETER_SETS);
        } catch (JacksonException e) {
            return List.of();
        }
        if (sets == null || sets.stream().anyMatch(set -> set == null || set.contains(null))) {
            return List.of();
        }
        return sets.stream()
                .map(set -> set.stream().map(maskingEngine::maskValue).toList())
                .toList();
    }
}
