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
 * operation; these contexts stand in for one, as the convention leaves it when the filters run.
 */
class UnparsedQueryTextObservationFilterTest {

    private static final String MASKED_TEXT_KEY = "peekaboot.db.query.text";

    private static final String MASKED_TO_THE_END_KEY = "peekaboot.db.query.masked-to-the-end";

    private static final String OPERATION_KEY = "db.operation.name";

    private static final String H2_URL = "jdbc:h2:mem:orders";

    private static final String MYSQL_URL = "jdbc:mysql://h/db";

    private static final String MERGE = "MERGE INTO walk_gap_scratch KEY (id) VALUES (1, 'pk-secret-42')";

    private final UnparsedQueryTextObservationFilter filter = new UnparsedQueryTextObservationFilter();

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
    void plainModeIsLeftAlone() throws SQLException {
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
            statement.execute("SELECT 'plain-secret'");
        }

        List<Observation.Context> queries = observations.stopped().stream()
                .filter(QueryContext.class::isInstance)
                .toList();
        assertThat(queries).hasSize(1);
        assertThat(keysOf(queries.getFirst())).contains("jdbc.query[0]").doesNotContain(MASKED_TEXT_KEY);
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
