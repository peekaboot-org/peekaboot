package org.peekaboot.backend.tracing.query;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.proxy.ParameterSetOperation;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import net.ttddyy.observation.tracing.DataSourceObservationListener;
import net.ttddyy.observation.tracing.QueryContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.testsupport.RecordingObservations;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;
import org.peekaboot.testsupport.ResultSets;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/**
 * Drives the filter the way an application does: a real H2 DataSource behind datasource-proxy
 * and datasource-micrometer's own listener, left at its defaults (parameter values off), and
 * the context read back in a handler's onStop - where the tracing handler tags the span from.
 */
class QueryParameterObservationFilterTest {

    private final RecordingObservations observations = new RecordingObservations();

    private DataSource dataSource;

    /** The table is created on the raw H2 source, so the only observations recorded are the test's own. */
    @BeforeEach
    void instrumentAnH2DataSource() throws SQLException {
        observations.registry().observationConfig().observationFilter(new QueryParameterObservationFilter());
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        try (Connection connection = h2.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE person (id BIGINT, name VARCHAR(100))");
        }
        DataSourceObservationListener listener = new DataSourceObservationListener(observations.registry());
        dataSource = ProxyDataSourceBuilder.create(h2)
                .listener(listener)
                .methodListener(listener)
                .build();
    }

    /** Set out of index order on purpose: the literals follow the placeholders, not the calls. */
    @Test
    void recordsAPreparedStatementsParametersInPlaceholderOrder() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement insert = connection.prepareStatement("INSERT INTO person (id, name) VALUES (?, ?)")) {
            insert.setString(2, "O'Brien");
            insert.setLong(1, 42);
            insert.executeUpdate();
        }

        assertThat(parametersTag()).isEqualTo("[[\"42\",\"'O''Brien'\"]]");
    }

    @Test
    void recordsOneParameterSetPerBatchEntry() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement insert = connection.prepareStatement("INSERT INTO person (id, name) VALUES (?, ?)")) {
            insert.setLong(1, 1);
            insert.setString(2, "Ann");
            insert.addBatch();
            insert.setLong(1, 2);
            insert.setString(2, "Bob");
            insert.addBatch();
            insert.executeBatch();
        }

        assertThat(parametersTag()).isEqualTo("[[\"1\",\"'Ann'\"],[\"2\",\"'Bob'\"]]");
    }

    /** A runaway batch should not turn one query into thousands of tag entries, and says how many it dropped. */
    @Test
    void capsTheNumberOfParameterSetsPerBatchAndCountsTheRest() throws SQLException {
        insertBatchOf(QueryParameterObservationFilter.MAX_PARAMETER_SETS + 2);

        JsonNode sets = PeekabootJson.MAPPER.readTree(parametersTag());
        assertThat(sets).hasSize(QueryParameterObservationFilter.MAX_PARAMETER_SETS);
        assertThat(sets.get(QueryParameterObservationFilter.MAX_PARAMETER_SETS - 1)
                        .get(0)
                        .asString(""))
                .isEqualTo(String.valueOf(QueryParameterObservationFilter.MAX_PARAMETER_SETS));
        assertThat(queryContext().getHighCardinalityKeyValue(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG))
                .extracting(KeyValue::getValue)
                .isEqualTo("2");
    }

    @Test
    void marksNothingForABatchWithinTheCap() throws SQLException {
        insertBatchOf(QueryParameterObservationFilter.MAX_PARAMETER_SETS);

        assertThat(PeekabootJson.MAPPER.readTree(parametersTag()))
                .hasSize(QueryParameterObservationFilter.MAX_PARAMETER_SETS);
        assertThat(queryContext().getHighCardinalityKeyValue(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG))
                .isNull();
    }

    /** A set of one such string is 1,002 characters: fifteen fit the budget, the sixteenth does not. */
    @Test
    void aBatchPastTheCharacterBudgetLeavesOutItsLaterSets() throws SQLException {
        List<String> names = names(1, 1_000);
        deleteBatchOf(40, names);

        assertThat(parameterSets()).hasSize(15).containsOnly(literals(names));
        assertThat(queryContext().getHighCardinalityKeyValue(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG))
                .extracting(KeyValue::getValue)
                .isEqualTo("25");
    }

    /** Sixteen sets of 1,000 characters each are the 16,000 exactly. */
    @Test
    void aBatchThatFillsTheCharacterBudgetExactlyKeepsEverySet() throws SQLException {
        deleteBatchOf(16, names(1, 998));

        assertThat(parameterSets()).hasSize(16);
        assertThat(queryContext().getHighCardinalityKeyValue(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG))
                .isNull();
    }

    /** Dropping the only set would leave the statement no parameter at all, so it keeps the ones that fit. */
    @Test
    void aSingleSetPastTheBudgetIsCutAndCountsWhatItLeftOut() throws SQLException {
        List<String> names = names(20, 1_000);
        deleteBatchOf(1, names);

        List<String> kept = new ArrayList<>(literals(names).subList(0, 15));
        kept.add("/* 5 parameters omitted */");
        assertThat(parameterSets()).containsExactly(kept);
        assertThat(queryContext().getHighCardinalityKeyValue(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG))
                .isNull();
    }

    @Test
    void setsAfterACutSetAreCountedAsOmitted() throws SQLException {
        deleteBatchOf(3, names(20, 1_000));

        assertThat(parameterSets())
                .singleElement()
                .satisfies(set -> assertThat(set).hasSize(16).last().isEqualTo("/* 5 parameters omitted */"));
        assertThat(queryContext().getHighCardinalityKeyValue(QueryParameterTags.OMITTED_PARAMETER_SETS_TAG))
                .extracting(KeyValue::getValue)
                .isEqualTo("2");
    }

    /** A number is rendered whole, so one can outgrow the budget on its own: 1 and 16,000 zeros. */
    @Test
    void aParameterPastTheBudgetOnItsOwnIsLeftOut() throws NoSuchMethodException {
        Method byIndex = PreparedStatement.class.getMethod("setBigDecimal", int.class, BigDecimal.class);
        QueryInfo query = new QueryInfo("SELECT ?");
        query.getParametersList().add(List.of(new ParameterSetOperation(byIndex, new Object[] {
            1, new BigDecimal("1E+16000")
        })));
        QueryContext context = new QueryContext();
        context.setQueryInfoList(List.of(query));

        new QueryParameterObservationFilter().map(context);

        assertThat(context.getHighCardinalityKeyValue(QueryParameterTags.PARAMETERS_TAG))
                .extracting(KeyValue::getValue)
                .isEqualTo("[[\"/* 1 parameter omitted */\"]]");
    }

    /** setNull's second argument is the SQL type, not a value. */
    @Test
    void rendersSetNullAsNull() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement insert = connection.prepareStatement("INSERT INTO person (id, name) VALUES (?, ?)")) {
            insert.setLong(1, 3);
            insert.setNull(2, Types.VARCHAR);
            insert.executeUpdate();
        }

        assertThat(parametersTag()).isEqualTo("[[\"3\",\"NULL\"]]");
    }

    /**
     * The driver writes the value as the clock of the Calendar's zone shows it, which is what Hibernate asks for with
     * hibernate.jdbc.time_zone. The literal must be what the database got, so the database says it here. It names the
     * offset, since a database that got the instant as well reads the bare literal in another zone.
     */
    @ParameterizedTest
    @CsvSource({"Pacific/Kiritimati, +14:00", "Pacific/Pago_Pago, -11:00", "Asia/Kolkata, +05:30"})
    void rendersAValueBoundWithACalendarInTheCalendarsZone(String zone, String offset) throws SQLException {
        Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone(zone));
        long instant = Instant.parse("2026-09-29T11:15:30.120Z").toEpochMilli();
        String note = "' /* UTC" + offset + " */";
        List<String> stored;
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement(
                        "SELECT CAST(? AS TIMESTAMP), CAST(? AS DATE), CAST(? AS TIME(3)), CAST(? AS TIMESTAMP)")) {
            select.setTimestamp(1, new Timestamp(instant), calendar);
            select.setDate(2, new Date(instant), calendar);
            select.setTime(3, new Time(instant), calendar);
            select.setTimestamp(4, null, calendar);
            try (ResultSet row = select.executeQuery()) {
                ResultSets.assertHasRow(row);
                stored = List.of(
                        "'" + row.getObject(1, LocalDateTime.class) + note,
                        "'" + row.getObject(2, LocalDate.class) + note,
                        "'" + row.getObject(3, LocalTime.class) + note,
                        "NULL");
            }
        }

        assertThat(parameterSets()).containsExactly(stored);
    }

    /** The driver's own text of such a value reads well, yet the database would take it for a plain string. */
    @Test
    void marksADriverObjectAsNoLiteral() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement select = connection.prepareStatement(
                        "SELECT CAST(? AS INT ARRAY), CAST(? AS CLOB), CAST(? AS BLOB), CAST(? AS CLOB)")) {
            Clob clob = connection.createClob();
            clob.setString(1, "a note");
            Blob blob = connection.createBlob();
            blob.setBytes(1, new byte[] {1});
            select.setArray(1, connection.createArrayOf("INTEGER", new Object[] {1, 2}));
            select.setClob(2, clob);
            select.setBlob(3, blob);
            select.setCharacterStream(4, new StringReader("a note"));
            select.executeQuery();
        }

        assertThat(parameterSets()).singleElement().satisfies(literals -> {
            assertThat(literals)
                    .hasSize(4)
                    .allSatisfy(literal -> assertThat(literal).startsWith("'").endsWith("' /* not a literal */"));
            assertThat(literals.getFirst()).contains("ARRAY [1, 2]");
        });
    }

    @Test
    void addsNoKeyToAPlainStatement() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.executeQuery("SELECT COUNT(*) FROM person").close();
        }

        assertThat(queryContext().getHighCardinalityKeyValue(QueryParameterTags.PARAMETERS_TAG))
                .isNull();
    }

    /** datasource-proxy still records one, empty, parameter set for it. */
    @Test
    void addsNoKeyToAPreparedStatementWithoutParameters() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement count = connection.prepareStatement("SELECT COUNT(*) FROM person")) {
            count.executeQuery().close();
        }

        assertThat(queryContext().getHighCardinalityKeyValue(QueryParameterTags.PARAMETERS_TAG))
                .isNull();
    }

    /** A CallableStatement's named parameters and its out-parameter registrations are no placeholders' values. */
    @Test
    void skipsParametersSetByNameAndOutParameterRegistrations() throws NoSuchMethodException {
        Method byIndex = PreparedStatement.class.getMethod("setString", int.class, String.class);
        Method byName = CallableStatement.class.getMethod("setString", String.class, String.class);
        Method outParameter = CallableStatement.class.getMethod("registerOutParameter", int.class, int.class);
        QueryInfo call = new QueryInfo("{call rename(?, ?)}");
        call.getParametersList()
                .add(List.of(
                        new ParameterSetOperation(byName, new Object[] {"name", "Ann"}),
                        new ParameterSetOperation(outParameter, new Object[] {2, Types.VARCHAR}),
                        new ParameterSetOperation(byIndex, new Object[] {1, "Bob"})));
        QueryContext context = new QueryContext();
        context.setQueryInfoList(List.of(call));

        new QueryParameterObservationFilter().map(context);

        assertThat(context.getHighCardinalityKeyValue(QueryParameterTags.PARAMETERS_TAG))
                .extracting(KeyValue::getValue)
                .isEqualTo("[[\"'Bob'\"]]");
    }

    /** A display-only capture must not fail the query it decorates; a driver-specific bind object's own toString() can throw. */
    @Test
    void addsNoTagWhenRenderingAParameterThrows() throws NoSuchMethodException {
        Method byIndex = PreparedStatement.class.getMethod("setObject", int.class, Object.class);
        Object poison = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("boom");
            }
        };
        QueryInfo query = new QueryInfo("SELECT 1");
        query.getParametersList().add(List.of(new ParameterSetOperation(byIndex, new Object[] {1, poison})));
        QueryContext context = new QueryContext();
        context.setQueryInfoList(List.of(query));

        new QueryParameterObservationFilter().map(context);

        assertThat(context.getHighCardinalityKeyValues()).isEmpty();
    }

    /** The listener sets the list before it starts the observation; a QueryContext built any other way may not have one. */
    @Test
    void leavesAQueryContextWithoutQueriesUntouched() {
        QueryContext context = new QueryContext();

        new QueryParameterObservationFilter().map(context);

        assertThat(context.getHighCardinalityKeyValues()).isEmpty();
    }

    @Test
    void leavesEveryOtherContextUntouched() {
        Observation.Context context = new Observation.Context();

        new QueryParameterObservationFilter().map(context);

        assertThat(context.getHighCardinalityKeyValues()).isEmpty();
    }

    private String parametersTag() {
        KeyValue tag = queryContext().getHighCardinalityKeyValue(QueryParameterTags.PARAMETERS_TAG);
        assertThat(tag)
                .as("the key the tracing handler turns into the span tag")
                .isNotNull();
        return tag.getValue();
    }

    private List<List<String>> parameterSets() {
        return PeekabootJson.MAPPER.readValue(parametersTag(), new TypeReference<>() {});
    }

    private QueryContext queryContext() {
        List<QueryContext> queries = observations.stopped().stream()
                .filter(QueryContext.class::isInstance)
                .map(QueryContext.class::cast)
                .toList();
        assertThat(queries)
                .as("one statement ran, so one query observation stopped")
                .hasSize(1);
        return queries.getFirst();
    }

    private void insertBatchOf(int size) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement insert = connection.prepareStatement("INSERT INTO person (id, name) VALUES (?, ?)")) {
            for (long id = 1; id <= size; id++) {
                insert.setLong(1, id);
                insert.setString(2, "n" + id);
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    /** A DELETE run as a batch of {@code sets} entries, each binding the same {@code names}. */
    private void deleteBatchOf(int sets, List<String> names) throws SQLException {
        String placeholders = String.join(", ", Collections.nCopies(names.size(), "?"));
        try (Connection connection = dataSource.getConnection();
                PreparedStatement delete =
                        connection.prepareStatement("DELETE FROM person WHERE name IN (" + placeholders + ")")) {
            for (int set = 0; set < sets; set++) {
                for (int index = 0; index < names.size(); index++) {
                    delete.setString(index + 1, names.get(index));
                }
                delete.addBatch();
            }
            delete.executeBatch();
        }
    }

    /** {@code count} strings of {@code length} characters, each of its own letter so their order shows. */
    private static List<String> names(int count, int length) {
        return IntStream.range(0, count)
                .mapToObj(index -> String.valueOf((char) ('a' + index)).repeat(length))
                .toList();
    }

    private static List<String> literals(List<String> names) {
        return names.stream().map(name -> "'" + name + "'").toList();
    }
}
