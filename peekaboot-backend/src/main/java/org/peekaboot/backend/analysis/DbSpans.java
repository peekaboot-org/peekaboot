package org.peekaboot.backend.analysis;

import io.micrometer.tracing.Span;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.DatabaseProductTag;
import org.peekaboot.backend.tracing.tags.MaskedQueryTextTag;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;
import org.peekaboot.backend.tracing.tags.Tags;

/**
 * The one definition of "database query span", shared by the summary count
 * ({@code TraceTreeMapper}, for a trace and for a subtree), the SLOW_QUERY issue
 * ({@link IssueDetector}) and the Queries tab ({@code QueryExtractor}), so the three numbers a
 * trace reports about its queries agree.
 *
 * <p>A query is the CLIENT side of a database call - the only side Peekaboot ever sees -
 * tagged either by the OpenTelemetry conventions ({@code db.*}) or by datasource-proxy
 * ({@code jdbc.query*}). {@code jdbc.*} alone is not enough: datasource-proxy's connection
 * and result-set spans carry {@code jdbc.datasource.name} and {@code jdbc.row-count} and are
 * not queries.
 */
public final class DbSpans {

    /** datasource-proxy's per-statement tag; a batch carries one per statement. */
    private static final Pattern BATCH_STATEMENT_TAG = Pattern.compile("jdbc\\.query\\[(\\d+)\\]");

    /** The name Hikari gives a pool nobody named. */
    private static final Pattern GENERATED_POOL_NAME = Pattern.compile("HikariPool-\\d+");

    private static final Set<String> OPEN_TELEMETRY_STATEMENT_TAGS = Set.of("db.query.text", "db.statement");

    private static final Set<String> PEEKABOOT_STATEMENT_TAGS = Set.of(
            MaskedQueryTextTag.KEY, QueryParameterTags.PARAMETERS_TAG, QueryParameterTags.OMITTED_PARAMETER_SETS_TAG);

    /** How {@link #sql} joins the statements of a batch. */
    public static final String STATEMENT_SEPARATOR = ";\n";

    private static final String RESULT_SET_SPAN_NAME = "result-set";
    private static final String ROW_COUNT_TAG = "jdbc.row-count";

    private DbSpans() {}

    public static boolean isQuery(SpanData span) {
        return isQuery(span.kind(), span.tags());
    }

    /**
     * The mapped twin. {@code SpanContents} drops the statement tags (see
     * {@link #isStatementTag}) once the statement is served as {@link SpanNode#statement}, so a
     * datasource-proxy query span, whose only qualifying tag was {@code jdbc.query[0]}, is
     * recognised by that field instead.
     */
    public static boolean isQuery(SpanNode span) {
        return span.statement() != null || isQuery(span.kind(), span.tags());
    }

    /** The tags {@link #sql} reads the statement from, and the parameter tags; served once as {@code SpanNode.statement}, not again as tags. */
    public static boolean isStatementTag(String key) {
        return PEEKABOOT_STATEMENT_TAGS.contains(key) || isInstrumentationStatementTag(key);
    }

    /** The tags an instrumentation records a statement's text under, as opposed to the ones Peekaboot adds. */
    public static boolean isInstrumentationStatementTag(String key) {
        return OPEN_TELEMETRY_STATEMENT_TAGS.contains(key) || isPlainModeStatementTag(key);
    }

    /** datasource-proxy's per-statement tag, {@code jdbc.query[N]}: where plain JDBC mode records a statement. */
    public static boolean isPlainModeStatementTag(String key) {
        return BATCH_STATEMENT_TAG.matcher(key).matches();
    }

    /** datasource-proxy's result-set span: the one that carries the row count of the query before it. */
    public static boolean isResultSet(SpanData span) {
        Map<String, String> tags = span.tags();
        return tags != null && isResultSet(span.name(), tags);
    }

    /** The parsed row count of a result-set span; null for any other span, or a count that does not parse. */
    public static Long rowCount(SpanData span) {
        Map<String, String> tags = span.tags();
        if (tags == null || !isResultSet(span.name(), tags)) {
            return null;
        }
        try {
            return Long.parseLong(tags.get(ROW_COUNT_TAG));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isResultSet(String name, Map<String, String> tags) {
        return RESULT_SET_SPAN_NAME.equals(name) && tags.containsKey(ROW_COUNT_TAG);
    }

    public static boolean isConnection(SpanData span) {
        return isConnection(span.name(), span.tags());
    }

    public static boolean isConnection(SpanNode span) {
        return isConnection(span.name(), span.tags());
    }

    /** datasource-micrometer's connection observation, named by {@code JdbcObservationDocumentation.CONNECTION}. */
    static boolean isConnection(String name, Map<String, String> tags) {
        return "connection".equals(name) && tags != null && Tags.anyKeyStartsWith(tags, "jdbc.datasource.");
    }

    private static boolean isQuery(Span.Kind kind, Map<String, String> tags) {
        return kind == Span.Kind.CLIENT && tags != null && Tags.anyKeyStartsWith(tags, "db.", "jdbc.query");
    }

    /** The {@link #statements} a query span carries as one text. Null when the instrumentation recorded none at all. */
    public static @Nullable String sql(SpanData span) {
        List<String> statements = statements(span);
        return statements.isEmpty() ? null : String.join(STATEMENT_SEPARATOR, statements);
    }

    /**
     * The statement a query span carries, unmasked: {@code db.query.text} (the current
     * OpenTelemetry convention) ahead of {@code db.statement} (its superseded spelling), then
     * Peekaboot's {@link MaskedQueryTextTag#KEY} for a statement the convention could not parse,
     * then datasource-proxy's {@code jdbc.query[N]} tags - a batch's statements in index
     * order - then the span's own name when it looks like SQL. Empty when the
     * instrumentation recorded no statement at all.
     */
    public static List<String> statements(SpanData span) {
        Map<String, String> tags = span.tags();
        if (tags != null) {
            String sql = Tags.first(tags, "db.query.text", "db.statement", MaskedQueryTextTag.KEY);
            List<String> statements = sql == null ? batchStatements(tags) : List.of(sql);
            if (!statements.isEmpty()) {
                return statements;
            }
        }
        return isSqlShaped(span.name()) ? List.of(span.name()) : List.of();
    }

    /**
     * The database a query span names: Peekaboot's own {@link DatabaseProductTag#KEY} first, then
     * with the same priority as {@link #sql} the current OpenTelemetry {@code db.system.name}
     * ahead of its superseded spelling {@code db.system}, then datasource-proxy's datasource name
     * or peer service. Null when nothing named one, as without a tag map.
     */
    public static @Nullable String system(@Nullable Map<String, String> tags) {
        if (tags == null) {
            return null;
        }
        return Tags.first(
                tags, DatabaseProductTag.KEY, "db.system.name", "db.system", "jdbc.datasource.name", "peer.service");
    }

    /**
     * The Hikari pool name, else datasource-proxy's datasource name; null when neither is tagged,
     * as without a tag map. A pool name Hikari generated ({@code HikariPool-1}) names nothing, so it
     * is skipped, the way datasource-micrometer skips it when it names a DataSource.
     */
    public static @Nullable String dataSourceName(@Nullable Map<String, String> tags) {
        if (tags == null) {
            return null;
        }
        String pool = tags.get("jdbc.datasource.pool");
        if (pool != null && !GENERATED_POOL_NAME.matcher(pool).matches()) {
            return pool;
        }
        return tags.get("jdbc.datasource.name");
    }

    /**
     * The pool a span ran on, for telling pools apart rather than naming them: the pool tag as recorded, a generated
     * {@code HikariPool-1} included since it is unique per pool, else the datasource name. That name is the database's,
     * which two pools can share.
     */
    static @Nullable String poolOf(Map<String, String> tags) {
        String pool = tags.get("jdbc.datasource.pool");
        return pool != null ? pool : tags.get("jdbc.datasource.name");
    }

    private static List<String> batchStatements(Map<String, String> tags) {
        Map<Integer, String> byIndex = new TreeMap<>();
        for (Map.Entry<String, String> entry : tags.entrySet()) {
            Matcher matcher = BATCH_STATEMENT_TAG.matcher(entry.getKey());
            if (matcher.matches()) {
                byIndex.put(Integer.parseInt(matcher.group(1)), entry.getValue());
            }
        }
        return List.copyOf(byIndex.values());
    }

    private static boolean isSqlShaped(String name) {
        if (name == null) {
            return false;
        }
        String upper = name.toUpperCase(Locale.ROOT);
        return upper.startsWith("SELECT ")
                || upper.startsWith("INSERT ")
                || upper.startsWith("UPDATE ")
                || upper.startsWith("DELETE ");
    }
}
