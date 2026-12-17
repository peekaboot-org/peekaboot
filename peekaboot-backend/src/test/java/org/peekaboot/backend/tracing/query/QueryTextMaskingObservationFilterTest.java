package org.peekaboot.backend.tracing.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import net.ttddyy.observation.tracing.ConnectionContext;
import net.ttddyy.observation.tracing.DataSourceObservationListener;
import net.ttddyy.observation.tracing.QueryContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.testsupport.RecordingObservations;

/**
 * The OpenTelemetry convention leaves a statement JSqlParser rejects without {@code db.query.text}, summary or
 * operation; these contexts stand in for one, as the convention leaves it when the filters run. The plain convention
 * tags each statement as {@code jdbc.query[N]}, as written; the {@code plain} contexts and the real listener stand in
 * for that.
 */
class QueryTextMaskingObservationFilterTest {

    private static final String MASKED_TEXT_KEY = "peekaboot.db.query.text";

    private static final String MASKED_TO_THE_END_KEY = "peekaboot.db.query.masked-to-the-end";

    private static final String OPERATION_KEY = "db.operation.name";

    private static final String H2_URL = "jdbc:h2:mem:orders";

    private static final String MYSQL_URL = "jdbc:mysql://h/db";

    private static final String MERGE = "MERGE INTO walk_gap_scratch KEY (id) VALUES (1, 'pk-secret-42')";

    private final QueryTextMaskingObservationFilter filter = new QueryTextMaskingObservationFilter();

    /** High-cardinality, so the text stays off the application's {@code jdbc.query} timer. */
    @Test
    void anUnparsedStatementGetsItsMaskedText() {
        Observation.Context query = filter.map(query(H2_URL, MERGE));

        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY))
                .isEqualTo(KeyValue.of(MASKED_TEXT_KEY, "MERGE INTO walk_gap_scratch KEY (id) VALUES (?, ?)"));
        assertThat(query.getLowCardinalityKeyValue(MASKED_TEXT_KEY)).isNull();
    }

    @Test
    void itNamesTheOperationFromTheFirstKeyword() {
        QueryContext unnamed = query(H2_URL, "  /* audit */ merge INTO t KEY (id) VALUES (1)");
        unnamed.setContextualName("orders");

        Observation.Context query = filter.map(unnamed);

        assertThat(query.getHighCardinalityKeyValue(OPERATION_KEY)).isEqualTo(KeyValue.of(OPERATION_KEY, "MERGE"));
        assertThat(query.getLowCardinalityKeyValue(OPERATION_KEY)).isNull();
        assertThat(query.getContextualName()).isEqualTo("MERGE");
    }

    @Test
    void anOperationTheInstrumentationNamedStays() {
        QueryContext named = query(H2_URL, MERGE);
        named.addLowCardinalityKeyValue(KeyValue.of(OPERATION_KEY, "UPSERT"));

        Observation.Context query = filter.map(named);

        assertThat(query.getHighCardinalityKeyValue(OPERATION_KEY)).isNull();
        assertThat(query.getLowCardinalityKeyValue(OPERATION_KEY)).isEqualTo(KeyValue.of(OPERATION_KEY, "UPSERT"));
    }

    /** The convention parsed the call and named it, but a callable never gets {@code db.query.text}. */
    @Test
    void aSpanTheInstrumentationNamedKeepsItsName() {
        Observation.Context query = filter.map(namedCall("call pk_note(?)"));

        assertThat(query.getContextualName()).isEqualTo("CALL pk_note");
        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY))
                .isEqualTo(KeyValue.of(MASKED_TEXT_KEY, "call pk_note(?)"));
        assertThat(query.getHighCardinalityKeyValue(OPERATION_KEY)).isNull();
    }

    @Test
    void aCallTheInstrumentationCouldNotNameIsNamedCall() {
        Observation.Context query = filter.map(query(MYSQL_URL, "call pk_note(?)"));

        assertThat(query.getContextualName()).isEqualTo("CALL");
        assertThat(query.getHighCardinalityKeyValue(OPERATION_KEY)).isEqualTo(KeyValue.of(OPERATION_KEY, "CALL"));
    }

    @Test
    void aJdbcEscapedCallTheInstrumentationCouldNotNameIsNamedCall() {
        Observation.Context query = filter.map(query(MYSQL_URL, "{call p(?)}"));

        assertThat(query.getContextualName()).isEqualTo("CALL");
        assertThat(query.getHighCardinalityKeyValue(OPERATION_KEY)).isEqualTo(KeyValue.of(OPERATION_KEY, "CALL"));
    }

    @Test
    void aJdbcEscapedCallMasksItsLiterals() {
        Observation.Context query = filter.map(namedCall("{call pk_note('pk-secret-call-17')}"));

        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY))
                .isEqualTo(KeyValue.of(MASKED_TEXT_KEY, "{call pk_note(?)}"));
        assertThat(query.getContextualName()).isEqualTo("CALL pk_note");
        assertThat(query.getAllKeyValues())
                .noneMatch(keyValue -> keyValue.getValue().contains("pk-secret-call-17"));
    }

    @Test
    void aStatementThatOpensWithNoWordKeepsItsName() {
        QueryContext unnamed = query(H2_URL, "(SELECT 1) UNION (SELECT 2)");
        unnamed.setContextualName("orders");

        Observation.Context query = filter.map(unnamed);

        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY))
                .isEqualTo(KeyValue.of(MASKED_TEXT_KEY, "(SELECT ?) UNION (SELECT ?)"));
        assertThat(query.getHighCardinalityKeyValue(OPERATION_KEY)).isNull();
        assertThat(query.getContextualName()).isEqualTo("orders");
    }

    /** The parsed text is already literal-free, and {@code DbSpans.sql} reads it ahead of Peekaboot's. */
    @ParameterizedTest
    @ValueSource(strings = {"db.query.text", "db.statement"})
    void aParsedStatementIsLeftAlone(String statementKey) {
        QueryContext parsed = query(H2_URL, MERGE);
        parsed.addHighCardinalityKeyValue(KeyValue.of(statementKey, "MERGE INTO walk_gap_scratch"));
        parsed.setContextualName("MERGE walk_gap_scratch");

        Observation.Context query = filter.map(parsed);

        assertThat(keysOf(query)).containsExactly(statementKey);
        assertThat(query.getContextualName()).isEqualTo("MERGE walk_gap_scratch");
    }

    /** datasource-micrometer's plain convention, run for real, tags every statement as {@code jdbc.query[N]}. */
    @Test
    void plainModeMasksEachStatementInPlace() throws SQLException {
        QueryContext query = onlyQuery(statement -> statement.execute("SELECT 'plain-secret', 42"));

        assertThat(query.getHighCardinalityKeyValue("jdbc.query[0]").getValue()).isEqualTo("SELECT ?, ?");
        assertThat(keysOf(query)).doesNotContain(MASKED_TEXT_KEY);
        assertThat(query.getAllKeyValues())
                .noneMatch(keyValue -> keyValue.getValue().contains("plain-secret"));
    }

    @Test
    void aPlainBatchMasksEveryStatement() throws SQLException {
        QueryContext query = onlyQuery(statement -> {
            statement.execute("CREATE TABLE t (id INT, note VARCHAR(8))");
            statement.addBatch("INSERT INTO t VALUES (1, 'a')");
            statement.addBatch("INSERT INTO t VALUES (2, 'b')");
            statement.executeBatch();
        });

        assertThat(query.getHighCardinalityKeyValue("jdbc.query[0]").getValue())
                .isEqualTo("INSERT INTO t VALUES (?, ?)");
        assertThat(query.getHighCardinalityKeyValue("jdbc.query[1]").getValue())
                .isEqualTo("INSERT INTO t VALUES (?, ?)");
    }

    /** One entry the masker cannot read to its end marks the span; the entries before it are masked as usual. */
    @Test
    void aBatchEntryMaskedToTheEndMarksTheSpan() {
        Observation.Context marked = filter.map(plain(H2_URL, "SELECT 1", "SELECT a FROM t WHERE b = 'C:\\'"));

        assertThat(marked.getHighCardinalityKeyValue("jdbc.query[0]").getValue())
                .isEqualTo("SELECT ?");
        assertThat(marked.getHighCardinalityKeyValue("jdbc.query[1]").getValue())
                .startsWith("SELECT a FROM t WHERE b = ?");
        assertThat(marked.getHighCardinalityKeyValue(MASKED_TO_THE_END_KEY).getValue())
                .isEqualTo("true");
        assertThat(keysOf(filter.map(plain(H2_URL, "SELECT 1", "SELECT 2")))).doesNotContain(MASKED_TO_THE_END_KEY);
    }

    @Test
    void aPreparedStatementKeepsItsPlaceholders() {
        Observation.Context bound = filter.map(plain(H2_URL, "SELECT * FROM t WHERE id = ?"));
        Observation.Context mixed = filter.map(plain(H2_URL, "SELECT * FROM t WHERE kind = 'A' AND id = ?"));

        assertThat(bound.getHighCardinalityKeyValue("jdbc.query[0]").getValue())
                .isEqualTo("SELECT * FROM t WHERE id = ?");
        assertThat(mixed.getHighCardinalityKeyValue("jdbc.query[0]").getValue())
                .isEqualTo("SELECT * FROM t WHERE kind = ? AND id = ?");
    }

    /** The convention names a call itself; plain mode only has the text to mask. */
    @Test
    void aPlainCallKeepsTheInstrumentationsName() {
        Observation.Context call = filter.map(plain(MYSQL_URL, "{call p('secret', 42)}"));

        assertThat(call.getHighCardinalityKeyValue("jdbc.query[0]").getValue()).isEqualTo("{call p(?, ?)}");
        assertThat(call.getContextualName()).isEqualTo("query");
        assertThat(keysOf(call)).doesNotContain(OPERATION_KEY, MASKED_TEXT_KEY);
    }

    @Test
    void aPlainStatementOnMySqlTreatsDoubleQuotesAsLiterals() {
        Observation.Context query = filter.map(plain(MYSQL_URL, "SELECT \"secret\" FROM t"));

        assertThat(query.getHighCardinalityKeyValue("jdbc.query[0]").getValue()).isEqualTo("SELECT ? FROM t");
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdbc:mysql://h/db", "jdbc:mariadb://h/db"})
    void aMySqlUrlTreatsDoubleQuotesAsLiterals(String url) {
        Observation.Context query = filter.map(query(url, "SELECT \"secret\" FROM t"));

        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY))
                .isEqualTo(KeyValue.of(MASKED_TEXT_KEY, "SELECT ? FROM t"));
    }

    /** MySQL behind {@code mysql+srv} or the AWS wrapper names no product, so its strings must not pass as names. */
    @ParameterizedTest
    @ValueSource(strings = {"jdbc:mysql+srv://h/db", "jdbc:aws-wrapper:mysql://h/db"})
    void anUnknownUrlTreatsDoubleQuotesAsLiterals(String url) {
        Observation.Context query = filter.map(query(url, "SELECT \"secret\" FROM t"));

        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY))
                .isEqualTo(KeyValue.of(MASKED_TEXT_KEY, "SELECT ? FROM t"));
    }

    @Test
    void anotherUrlTreatsDoubleQuotesAsIdentifiers() {
        Observation.Context query = filter.map(query(H2_URL, "SELECT \"Name\" FROM t"));

        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY))
                .isEqualTo(KeyValue.of(MASKED_TEXT_KEY, "SELECT \"Name\" FROM t"));
    }

    /** Text read only up to a point matches other statements that start the same way, so the span says so. */
    @Test
    void aStatementMaskedToTheEndIsMarked() {
        Observation.Context query = filter.map(query(H2_URL, "SELECT a FROM t WHERE b = 'C:\\'"));

        assertThat(query.getHighCardinalityKeyValue(MASKED_TO_THE_END_KEY))
                .isEqualTo(KeyValue.of(MASKED_TO_THE_END_KEY, "true"));
        assertThat(filter.map(query(H2_URL, MERGE)).getHighCardinalityKeyValue(MASKED_TO_THE_END_KEY))
                .isNull();
    }

    @Test
    void aBatchIsJoinedLikeDbSpansJoinsIt() {
        Observation.Context query =
                filter.map(query(H2_URL, "INSERT INTO t VALUES (1, 'a')", "INSERT INTO t VALUES (2, 'b')"));

        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY))
                .isEqualTo(KeyValue.of(MASKED_TEXT_KEY, "INSERT INTO t VALUES (?, ?);\nINSERT INTO t VALUES (?, ?)"));
    }

    @Test
    void aQueryWithNoStatementGetsNoText() {
        assertThat(keysOf(filter.map(new QueryContext()))).isEmpty();
    }

    @Test
    void aConnectionIsLeftAlone() {
        ConnectionContext connection = new ConnectionContext();
        connection.setUrl(H2_URL);

        assertThat(keysOf(filter.map(connection))).isEmpty();
    }

    /** The filter runs inside the application's JDBC call, so a statement it cannot read must not fail that call. */
    @Test
    void aStatementThatCannotBeReadLeavesTheContextAsItWas() {
        QueryContext unreadable = query(H2_URL);
        unreadable.setQueryInfoList(List.of(new QueryInfo() {
            @Override
            public String getQuery() {
                throw new IllegalStateException("cannot read the statement");
            }
        }));
        unreadable.setContextualName("orders");

        Observation.Context query = filter.map(unreadable);

        assertThat(query).isSameAs(unreadable);
        assertThat(query.getHighCardinalityKeyValue(MASKED_TEXT_KEY)).isNull();
        assertThat(query.getContextualName()).isEqualTo("orders");
    }

    private static QueryContext query(String url, String... statements) {
        QueryContext query = new QueryContext();
        query.setUrl(url);
        query.setQueryInfoList(Arrays.stream(statements).map(QueryInfo::new).toList());
        return query;
    }

    private static QueryContext plain(String url, String... statements) {
        QueryContext query = new QueryContext();
        query.setUrl(url);
        query.setContextualName("query");
        query.setQueryInfoList(Arrays.stream(statements).map(QueryInfo::new).toList());
        for (int i = 0; i < statements.length; i++) {
            query.addHighCardinalityKeyValue(KeyValue.of("jdbc.query[" + i + "]", statements[i]));
        }
        return query;
    }

    /** Runs the work through datasource-micrometer's real listener over H2 and returns the one query it observed. */
    private QueryContext onlyQuery(StatementWork work) throws SQLException {
        RecordingObservations observations = new RecordingObservations();
        observations.registry().observationConfig().observationFilter(filter);
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID());
        DataSourceObservationListener listener = new DataSourceObservationListener(observations.registry());
        DataSource dataSource = ProxyDataSourceBuilder.create(h2)
                .listener(listener)
                .methodListener(listener)
                .build();

        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            work.run(statement);
        }

        List<QueryContext> queries = observations.stopped().stream()
                .filter(QueryContext.class::isInstance)
                .map(QueryContext.class::cast)
                .toList();
        return queries.getLast();
    }

    @FunctionalInterface
    private interface StatementWork {
        void run(Statement statement) throws SQLException;
    }

    private static QueryContext namedCall(String statement) {
        QueryContext call = query(MYSQL_URL, statement);
        call.setContextualName("CALL pk_note");
        call.addLowCardinalityKeyValue(KeyValue.of(OPERATION_KEY, "CALL"));
        return call;
    }

    private static List<String> keysOf(Observation.Context context) {
        return context.getAllKeyValues().stream().map(KeyValue::getKey).toList();
    }
}
