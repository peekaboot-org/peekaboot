package org.peekaboot.backend.tracing.query;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import java.util.List;
import java.util.stream.Collectors;
import net.osslabz.jdbc.DatabaseProduct;
import net.osslabz.jdbc.JdbcUrlParser;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.observation.tracing.QueryContext;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.tracing.tags.MaskedQueryTextTag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps literals off a query span, whichever way the instrumentation recorded the statement.
 *
 * <p>Under datasource-micrometer's OpenTelemetry convention a plain statement's text is kept only from a successful
 * JSqlParser parse, so for the rest this filter puts the text on the span as {@link MaskedQueryTextTag#KEY}, every
 * literal masked. Only where the convention named no operation is the span named after the statement's first keyword,
 * which then also becomes its {@code db.operation.name}. A callable statement always reaches this path, since the
 * convention records no text for it, and keeps the name the convention gave it when the call parsed.
 *
 * <p>In plain JDBC mode the instrumentation records each statement as {@code jdbc.query[N]}, literals as written.
 * Those values are masked in place, each statement of a batch on its own, and the span keeps the name it has.
 *
 * <p>Either way, text the masker could read only up to some point also gets
 * {@link MaskedQueryTextTag#MASKED_TO_THE_END_KEY}.
 *
 * <p>A filter rather than a handler, like {@link QueryParameterObservationFilter}: the convention's key values are
 * on the context before the filters run, and the tracing handler copies them onto the span in its {@code onStop}
 * after them. High-cardinality, because {@code DefaultMeterObservationHandler} copies low-cardinality keys onto
 * the {@code jdbc.query} timer.
 */
public final class QueryTextMaskingObservationFilter implements ObservationFilter {

    private static final Logger log = LoggerFactory.getLogger(QueryTextMaskingObservationFilter.class);

    private static final String OPERATION_NAME = "db.operation.name";

    @Override
    public Observation.Context map(Observation.Context context) {
        if (context instanceof QueryContext query) {
            try {
                DatabaseProduct product = JdbcUrlParser.detectDatabaseProduct(query.getUrl());
                List<KeyValue> plainStatements = plainModeStatements(query);
                if (!plainStatements.isEmpty()) {
                    maskPlainModeStatements(query, plainStatements, product);
                } else if (!recordsAStatement(query)) {
                    tagUnparsedStatement(query, product);
                }
            } catch (RuntimeException e) {
                // runs inside the application's JDBC call; the masker must never fail it
                log.debug("Failed to record the masked statement text: {}", e.getMessage());
            }
        }
        return context;
    }

    private static List<KeyValue> plainModeStatements(Observation.Context context) {
        return context.getHighCardinalityKeyValues().stream()
                .filter(keyValue -> DbSpans.isPlainModeStatementTag(keyValue.getKey()))
                .toList();
    }

    private static void maskPlainModeStatements(
            QueryContext query, List<KeyValue> statements, DatabaseProduct product) {
        List<SqlLiteralMasker.MaskedSql> masked = statements.stream()
                .map(statement -> SqlLiteralMasker.mask(statement.getValue(), product))
                .toList();
        boolean maskedToTheEnd = false;
        for (int i = 0; i < statements.size(); i++) {
            // adding a key the context already has replaces its value
            query.addHighCardinalityKeyValue(
                    KeyValue.of(statements.get(i).getKey(), masked.get(i).text()));
            maskedToTheEnd |= masked.get(i).maskedToTheEnd();
        }
        if (maskedToTheEnd) {
            query.addHighCardinalityKeyValue(KeyValue.of(MaskedQueryTextTag.MASKED_TO_THE_END_KEY, "true"));
        }
    }

    private static void tagUnparsedStatement(QueryContext query, DatabaseProduct product) {
        List<QueryInfo> statements = query.getQueryInfoList();
        if (statements != null && !statements.isEmpty()) {
            String text = statements.stream()
                    .map(QueryInfo::getQuery)
                    .collect(Collectors.joining(DbSpans.STATEMENT_SEPARATOR));
            SqlLiteralMasker.MaskedSql masked = SqlLiteralMasker.mask(text, product);
            query.addHighCardinalityKeyValue(KeyValue.of(MaskedQueryTextTag.KEY, masked.text()));
            if (masked.maskedToTheEnd()) {
                query.addHighCardinalityKeyValue(KeyValue.of(MaskedQueryTextTag.MASKED_TO_THE_END_KEY, "true"));
            }
            nameTheOperation(query, SqlLiteralMasker.firstKeyword(masked.text(), product));
        }
    }

    private static boolean recordsAStatement(Observation.Context context) {
        return context.getAllKeyValues().stream()
                .anyMatch(keyValue -> DbSpans.isInstrumentationStatementTag(keyValue.getKey()));
    }

    private static void nameTheOperation(Observation.Context context, @Nullable String keyword) {
        if (keyword == null) {
            return;
        }
        if (context.getLowCardinalityKeyValue(OPERATION_NAME) == null
                && context.getHighCardinalityKeyValue(OPERATION_NAME) == null) {
            context.addHighCardinalityKeyValue(KeyValue.of(OPERATION_NAME, keyword));
            context.setContextualName(keyword);
        }
    }
}
