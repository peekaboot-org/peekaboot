package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import net.ttddyy.observation.tracing.DataSourceObservationListener;
import net.ttddyy.observation.tracing.QueryContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.tracing.query.QueryParameterObservationFilter;
import org.peekaboot.backend.tracing.tags.QueryParameterTags;
import org.peekaboot.testsupport.ResultSets;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The literal recorded for a timestamp bound with a Calendar, held against what PostgreSQL finds for the bound value
 * itself. Its driver sends the instant, and a bare literal has none, so only here do the two column types differ.
 */
@StartsContainers
class CalendarBoundTimesIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES);

    private static final Timestamp MOMENT = Timestamp.from(Instant.parse("2026-09-29T09:00:00Z"));

    private final List<QueryContext> queries = new ArrayList<>();

    private Connection connection;

    private DataSource observed;

    @BeforeEach
    void createMoments() throws SQLException {
        connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        try (Statement statement = connection.createStatement()) {
            statement.execute("create temporary table moments (plain timestamp, zoned timestamptz)");
        }
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig()
                .observationFilter(new QueryParameterObservationFilter())
                .observationHandler(new QueryRecorder());
        DataSourceObservationListener listener = new DataSourceObservationListener(registry);
        observed = ProxyDataSourceBuilder.create(new SingleConnectionDataSource(connection, true))
                .listener(listener)
                .methodListener(listener)
                .build();
    }

    @AfterEach
    void close() throws SQLException {
        connection.close();
    }

    @ParameterizedTest
    @CsvSource({"Pacific/Kiritimati, +14:00", "Asia/Kolkata, +05:30"})
    void aLiteralInAnotherZoneThanTheJvmsNamesItsOffset(String zone, String offset) throws SQLException {
        Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone(zone));
        insert(calendar);

        String literal = literalFor("plain", calendar);

        assertThat(literal).endsWith("' /* UTC" + offset + " */");
        assertThat(literalFor("zoned", calendar)).isEqualTo(literal);
        assertThat(rowsWhere("plain = " + literal)).isOne();
        assertThat(rowsWhere("zoned = " + literal))
                .as("a bare literal means the session's zone, which is why it names its own")
                .isZero();
        assertThat(rowsWhere("zoned = " + literal.replace("' /* UTC" + offset + " */", offset + "'")))
                .isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain", "zoned"})
    void aLiteralInTheJvmsZoneFindsWhatTheBoundValueFinds(String column) throws SQLException {
        Calendar calendar = Calendar.getInstance(TimeZone.getDefault());
        insert(calendar);

        String literal = literalFor(column, calendar);

        assertThat(literal).endsWith("'");
        assertThat(rowsWhere(column + " = " + literal)).isOne();
    }

    private void insert(Calendar calendar) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("insert into moments values (?, ?)")) {
            insert.setTimestamp(1, MOMENT, calendar);
            insert.setTimestamp(2, MOMENT, calendar);
            insert.executeUpdate();
        }
    }

    /** The literal recorded while the bound value finds the one row. */
    private String literalFor(String column, Calendar calendar) throws SQLException {
        queries.clear();
        try (Connection proxied = observed.getConnection();
                PreparedStatement select =
                        proxied.prepareStatement("select count(*) from moments where " + column + " = ?")) {
            select.setTimestamp(1, MOMENT, calendar);
            try (ResultSet count = select.executeQuery()) {
                ResultSets.assertHasRow(count);
                assertThat(count.getInt(1)).isOne();
            }
        }
        assertThat(queries).hasSize(1);
        KeyValue tag = queries.getFirst().getHighCardinalityKeyValue(QueryParameterTags.PARAMETERS_TAG);
        return JsonMapper.shared().readTree(tag.getValue()).get(0).get(0).asString();
    }

    private int rowsWhere(String condition) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet count = statement.executeQuery("select count(*) from moments where " + condition)) {
            ResultSets.assertHasRow(count);
            return count.getInt(1);
        }
    }

    private final class QueryRecorder implements ObservationHandler<QueryContext> {

        @Override
        public void onStop(QueryContext context) {
            queries.add(context);
        }

        @Override
        public boolean supportsContext(Observation.Context context) {
            return context instanceof QueryContext;
        }
    }
}
