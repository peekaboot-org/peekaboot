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
 * Puts a query's text on its span as {@link MaskedQueryTextTag#KEY}, every literal masked, when the
 * instrumentation recorded none: datasource-micrometer's OpenTelemetry convention keeps a plain statement's text
 * only from a successful JSqlParser parse. Text the masker could read only up to some point also gets
 * {@link MaskedQueryTextTag#MASKED_TO_THE_END_KEY}. Only where the convention named no operation is the span named
 * after the statement's first keyword, which then also becomes its {@code db.operation.name}. A callable statement
 * always reaches this filter, since the convention records no text for it, and keeps the name the convention gave it
 * when the call parsed.
 *
 * <p>A filter rather than a handler, like {@link QueryParameterObservationFilter}: the convention's key values are
 * on the context before the filters run, and the tracing handler copies them onto the span in its {@code onStop}
 * after them. High-cardinality, because {@code DefaultMeterObservationHandler} copies low-cardinality keys onto
 * the {@code jdbc.query} timer.
 */
public final class UnparsedQueryTextObservationFilter implements ObservationFilter {

    private static final Logger log = LoggerFactory.getLogger(UnparsedQueryTextObservationFilter.class);

    private static final String OPERATION_NAME = "db.operation.name";

    @Override
    public Observation.Context map(Observation.Context context) {
        if (context instanceof QueryContext query && !recordsAStatement(query)) {
            try {
                List<QueryInfo> statements = query.getQueryInfoList();
                if (statements != null && !statements.isEmpty()) {
                    String text = statements.stream()
                            .map(QueryInfo::getQuery)
                            .collect(Collectors.joining(DbSpans.STATEMENT_SEPARATOR));
                    DatabaseProduct product = JdbcUrlParser.detectDatabaseProduct(query.getUrl());
                    SqlLiteralMasker.MaskedSql masked = SqlLiteralMasker.mask(text, product);
                    context.addHighCardinalityKeyValue(KeyValue.of(MaskedQueryTextTag.KEY, masked.text()));
                    if (masked.maskedToTheEnd()) {
                        context.addHighCardinalityKeyValue(
                                KeyValue.of(MaskedQueryTextTag.MASKED_TO_THE_END_KEY, "true"));
                    }
                    nameTheOperation(context, SqlLiteralMasker.firstKeyword(masked.text(), product));
                }
            } catch (RuntimeException e) {
                // runs inside the application's JDBC call; the masker must never fail it
                log.debug("Failed to record the masked statement text: {}", e.getMessage());
            }
        }
        return context;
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
