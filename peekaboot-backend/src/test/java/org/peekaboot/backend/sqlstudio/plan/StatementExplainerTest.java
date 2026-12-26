package org.peekaboot.backend.sqlstudio.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.sqlstudio.CheckedStatement;
import org.peekaboot.backend.sqlstudio.RecordingDataSource;
import org.peekaboot.backend.sqlstudio.RunningStatements;
import org.peekaboot.backend.sqlstudio.StatementCancelledException;
import org.peekaboot.backend.sqlstudio.StatementRefusedException;
import org.peekaboot.backend.sqlstudio.StudioBusyException;
import org.peekaboot.backend.sqlstudio.StudioConnection;
import org.peekaboot.backend.sqlstudio.StudioConnections;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.ResultSets;

class StatementExplainerTest {

    private final JdbcDataSource database = new JdbcDataSource();
    private final RunningStatements running = new RunningStatements();

    @BeforeEach
    void createDatabase() throws SQLException {
        database.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        execute("create table t (id int)");
    }

    @AfterEach
    void dropDatabase() throws SQLException {
        execute("shutdown");
    }

    @Test
    void h2GivesItsPlanAsText() throws SQLException {
        StatementPlan plan = explain(database, "select id from t where id = 5", false);

        assertThat(plan.root()).isNull();
        assertThat(plan.raw()).contains("PUBLIC.T.tableScan").startsWith("SELECT");
        assertThat(plan.findings()).isEmpty();
        assertThat(plan.timings()).isFalse();
    }

    /** H2 calls a deterministic function while it plans, and ignores that the connection is read-only. */
    @Test
    void whatPlanningChangesIsRolledBack() throws SQLException {
        execute("create alias writes deterministic for \"" + Planning.class.getName() + ".writes\"");

        assertThat(explain(database, "select id from t where id = writes()", false)
                        .raw())
                .contains("= 7");

        assertThat(rows()).isZero();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "analyze delete from t | this ANALYZE statement",
                "(analyze) insert into t values (2) | this ANALYZE statement",
                "create table u (id int) | this CREATE statement",
                "select 1; insert into t values (2) | one statement at a time"
            })
    void aStatementThatIsNeitherQueryNorChangeIsRefused(String sql, String message) throws SQLException {
        execute("insert into t values (1)");

        assertThatThrownBy(() -> explain(database, sql, false))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessageContaining(message);

        assertThat(rows()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"insert into t values (1)", "delete from t", "values (1)", "table t", "show tables"})
    void realTimingsNeedASelectOrAWith(String sql) {
        assertThatThrownBy(() -> explain(database, sql, true))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessage("Real timings run the statement, so they need a SELECT or WITH statement.");
    }

    @Test
    void h2HasNoRealTimings() {
        assertThatThrownBy(() -> explain(database, "select 1", true))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessage("SQL Studio cannot read real timings from this database.");
    }

    @Test
    void aDatabaseWithoutAReaderIsRefused() {
        StatementExplainer noReaders = explainer(new PlanReaders(List.of()));

        assertThatThrownBy(() -> noReaders.explain("a", "db", database, "select 1", false))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessage("SQL Studio cannot explain statements on H2.");
    }

    @Test
    void theConnectionIsReadOnlyAndRolledBack() throws SQLException {
        RecordingDataSource recording = new RecordingDataSource(database, true, false);

        explain(recording, "delete from t", false);

        assertThat(recording.calls()).containsSubsequence("setReadOnly", "createStatement", "rollback", "close");
        assertThat(recording.calls()).doesNotContain("commit");
    }

    @Test
    void aDriverThatRefusesReadOnlyFailsTheExplain() {
        RecordingDataSource refusing = new RecordingDataSource(database, true, false).failing("setReadOnly");

        try (LogCapture log = LogCapture.attach(StudioConnection.class)) {
            assertThatThrownBy(() -> explain(refusing, "select 1", false))
                    .isInstanceOf(SQLException.class)
                    .hasMessage("setReadOnly failed");
            assertThat(log.events())
                    .singleElement()
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .asString()
                    .contains("could not restore read-only");
        }

        assertThat(refusing.calls()).doesNotContain("createStatement");
    }

    @ParameterizedTest
    @CsvSource({"drop table t, false", "delete from t, true", "select 1; select 2, false"})
    void aRefusalNeedsNoConnectionWhereTheProductIsKnown(String sql, boolean timings) {
        RecordingDataSource recording = new RecordingDataSource(database, true, false);
        StatementExplainer knowing = explainer(new PlanReaders(List.of(new RawPlanReader())), DatabaseProduct.H2);

        assertThatThrownBy(() -> knowing.explain("a", "db", recording, sql, timings))
                .isInstanceOf(StatementRefusedException.class);

        assertThat(recording.calls()).isEmpty();
    }

    /** Refused before a connection is borrowed, or it would wait for the pool's only one. */
    @Test
    void aDataSourceInUseIsBusy() throws SQLException {
        RecordingDataSource recording = new RecordingDataSource(database, true, false);
        try (RunningStatements.Claim _ = running.claim("other", "db")) {
            assertThatThrownBy(() -> explain(recording, "select 1", false)).isInstanceOf(StudioBusyException.class);
        }
        assertThat(recording.calls()).isEmpty();

        assertThat(explain(recording, "select 1", false).raw()).isNotEmpty();
    }

    @Test
    void aCancelAfterTheLastDriverCallStillCancels() {
        RawPlanReader reader = new RawPlanReader();
        PlanReader cancelledAtTheEnd = new PlanReader() {
            @Override
            public boolean supports(DatabaseMetaData metaData) throws SQLException {
                return reader.supports(metaData);
            }

            @Override
            public StatementPlan explain(
                    Connection connection, CheckedStatement statement, boolean timings, PlanCall call)
                    throws SQLException {
                StatementPlan plan = reader.explain(connection, statement, timings, call);
                assertThat(running.cancel("a")).isTrue();
                return plan;
            }
        };

        assertThatThrownBy(() -> explainer(new PlanReaders(List.of(cancelledAtTheEnd)))
                        .explain("a", "db", database, "select 1", false))
                .isInstanceOf(StatementCancelledException.class);
    }

    /** MySQL's driver connects to MariaDB as well and calls it MySQL. */
    @ParameterizedTest
    @CsvSource({
        "H2, 2.4.240 (2025-09-22), true, false",
        "MariaDB, 11.8.3-MariaDB, true, false",
        "MySQL, 5.5.5-10.11.6-MariaDB-1:10.11.6+maria~ubu2204, true, false",
        "MySQL, 9.7.0, false, true",
        "PostgreSQL, 19.0, false, false"
    })
    void theReadersKnowTheirDatabasesByTheServer(String product, String version, boolean raw, boolean mySql)
            throws SQLException {
        assertThat(new RawPlanReader().supports(server(product, version))).isEqualTo(raw);
        assertThat(new MySqlPlanReader().supports(server(product, version))).isEqualTo(mySql);
    }

    @Test
    void theFirstReaderThatSupportsTheDatabaseIsUsed() throws SQLException {
        PostgresPlanReader postgres = new PostgresPlanReader();
        PlanReaders readers = new PlanReaders(List.of(new RawPlanReader(), postgres));

        assertThat(readers.forDatabase(server("PostgreSQL", "19.0"))).containsSame(postgres);
        assertThat(readers.forDatabase(server("Oracle", "23"))).isEmpty();
    }

    private StatementPlan explain(DataSource dataSource, String sql, boolean timings) throws SQLException {
        return explainer(new PlanReaders(List.of(new PostgresPlanReader(), new RawPlanReader())))
                .explain("a", "db", dataSource, sql, timings);
    }

    private StatementExplainer explainer(PlanReaders readers) {
        return explainer(readers, DatabaseProduct.UNKNOWN);
    }

    /** {@code known}: what the pool says before it gives a connection. */
    private StatementExplainer explainer(PlanReaders readers, DatabaseProduct known) {
        return new StatementExplainer(
                new StudioConnections((_, _) -> {}, _ -> known), running, readers, Duration.ofSeconds(30));
    }

    private static DatabaseMetaData server(String product, String version) {
        return (DatabaseMetaData) Proxy.newProxyInstance(
                DatabaseMetaData.class.getClassLoader(),
                new Class<?>[] {DatabaseMetaData.class},
                (_, method, _) -> switch (method.getName()) {
                    case "getDatabaseProductName" -> product;
                    case "getDatabaseProductVersion" -> version;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = database.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private int rows() throws SQLException {
        try (Connection connection = database.getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("select count(*) from t")) {
            ResultSets.assertHasRow(result);
            return result.getInt(1);
        }
    }

    /** Called by H2, which needs it public. */
    public static final class Planning {

        private Planning() {}

        public static int writes(Connection connection) throws SQLException {
            try (Statement statement = connection.createStatement()) {
                statement.execute("insert into t values (1)");
            }
            return 7;
        }
    }
}
