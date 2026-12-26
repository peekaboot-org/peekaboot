package org.peekaboot.backend.sqlstudio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Function;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.h2.jdbcx.JdbcDataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.ReducedClassPath;
import org.peekaboot.testsupport.ResultSets;
import org.peekaboot.testsupport.SettledHikariDataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.util.ClassUtils;

class StudioConnectionsTest {

    /** The ways an application's DataSource bean may stand in front of its pool. */
    enum Wrapping {
        PLAIN {
            @Override
            DataSource around(DataSource primary, DataSource readOnly) {
                return primary;
            }
        },
        PROXY {
            @Override
            DataSource around(DataSource primary, DataSource readOnly) {
                return ProxyDataSourceBuilder.create(primary).buildProxy();
            }
        },
        LAZY {
            @Override
            DataSource around(DataSource primary, DataSource readOnly) {
                return new LazyConnectionDataSourceProxy(primary);
            }
        },
        LAZY_AROUND_PROXY {
            @Override
            DataSource around(DataSource primary, DataSource readOnly) {
                return LAZY.around(PROXY.around(primary, readOnly), readOnly);
            }
        },
        LAZY_WITH_READ_ONLY_POOL {
            @Override
            DataSource around(DataSource primary, DataSource readOnly) {
                LazyConnectionDataSourceProxy lazy = new LazyConnectionDataSourceProxy(primary);
                lazy.setReadOnlyDataSource(readOnly);
                return lazy;
            }
        };

        abstract DataSource around(DataSource primary, DataSource readOnly);
    }

    private final JdbcDataSource database = database();
    private final HikariDataSource primary = pool(database);
    private final HikariDataSource readOnly = pool(database());

    private final StudioConnections connections =
            new StudioConnections(new HikariPoolInfo()::evict, _ -> DatabaseProduct.UNKNOWN);

    @AfterEach
    void closePools() {
        primary.close();
        readOnly.close();
    }

    @ParameterizedTest
    @EnumSource
    void aSessionChangeNeverReachesTheNextBorrower(Wrapping wrapping) throws SQLException {
        DataSource dataSource = wrapping.around(primary, readOnly);

        try (StudioConnection studio = connections.open(dataSource, true)) {
            execute(studio.connection(), "SET @x = 1");
            assertThat(queryInt(studio.connection(), "select @x")).isEqualTo(1);
        }

        try (Connection next = dataSource.getConnection()) {
            assertThat(queryInt(next, "select @x")).isNull();
        }
    }

    @ParameterizedTest
    @EnumSource
    void noRoundLosesAPoolSlot(Wrapping wrapping) throws SQLException {
        DataSource dataSource = wrapping.around(primary, readOnly);

        for (int round = 0; round < 10; round++) {
            try (StudioConnection studio = connections.open(dataSource, true)) {
                execute(studio.connection(), "select 1");
            }
        }

        readOnly.getConnection().close();
        assertThat(activeIn(primary)).isZero();
        assertThat(activeIn(readOnly)).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void aReadOnlyStatementRunsReadOnlyOnThePrimaryPool(Wrapping wrapping) throws SQLException {
        try (HikariDataSource pool = pool(new RecordingDataSource(database, true, false));
                StudioConnection studio = connections.open(wrapping.around(pool, readOnly), true)) {
            execute(studio.connection(), "select 1");

            assertThat(studio.connection().isReadOnly()).isTrue();
            assertThat(activeIn(pool)).isEqualTo(1);
            assertThat(readOnly.isRunning()).isFalse();
        }
    }

    @Test
    void theWrapperSeesItsConnectionClosed() throws SQLException {
        List<String> calls = new CopyOnWriteArrayList<>();
        DataSource dataSource = ProxyDataSourceBuilder.create(primary)
                .afterMethod(context -> calls.add(context.getMethod().getName()))
                .buildProxy();

        connections.open(dataSource, true).close();

        assertThat(calls).endsWith("close").containsOnlyOnce("close");
    }

    @Test
    void aConnectionOfAnotherPoolThanTheDataSourceNamesGoesBackToItsOwn() throws SQLException {
        SwitchingDataSource routing = new SwitchingDataSource(primary, readOnly);
        readOnly.getConnection().close();

        StudioConnection studio = connections.open(routing, false);
        execute(studio.connection(), "select 1");
        routing.useSecond = true;
        studio.close();

        assertThat(primary.getHikariPoolMXBean().getIdleConnections()).isEqualTo(1);
        try (Connection next = primary.getConnection()) {
            assertThat(next.getAutoCommit()).isTrue();
        }
    }

    @ParameterizedTest(name = "auto-commit {0}, read-only {1}")
    @CsvSource({"true, false", "false, true"})
    void aConnectionOfAnotherKindOfPoolGetsItsSettingsBack(boolean autoCommit, boolean readOnly) throws SQLException {
        RecordingDataSource recording = new RecordingDataSource(database, autoCommit, readOnly);

        try (StudioConnection studio = connections.open(recording, true)) {
            assertThat(studio.connection().getAutoCommit()).isFalse();
            assertThat(studio.connection().isReadOnly()).isTrue();
        }

        assertThat(recording.autoCommitWhenClosed()).isEqualTo(autoCommit);
        assertThat(recording.readOnlyWhenClosed()).isEqualTo(readOnly);
    }

    @Test
    void aStatementThatMayWriteRunsOnAWritableConnection() throws SQLException {
        try (StudioConnection studio = connections.open(new RecordingDataSource(database, true, false), false)) {
            assertThat(studio.connection().isReadOnly()).isFalse();
        }
    }

    @Test
    void aChangeThatIsNotCommittedIsRolledBack() throws SQLException {
        createTable();

        try (StudioConnection studio = connections.open(primary, false)) {
            execute(studio.connection(), "insert into t values (1)");
        }

        assertThat(rows()).isZero();
    }

    @Test
    void aCommittedChangeStays() throws SQLException {
        createTable();

        try (StudioConnection studio = connections.open(primary, false)) {
            execute(studio.connection(), "insert into t values (1)");
            studio.commit();
        }

        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void aFailedCommitIsReportedAndRolledBack() throws SQLException {
        createTable();
        RecordingDataSource recording = new RecordingDataSource(database, true, false).failing("commit");

        try (StudioConnection studio = connections.open(recording, false)) {
            execute(studio.connection(), "insert into t values (1)");

            assertThatThrownBy(studio::commit).isInstanceOf(SQLException.class).hasMessage("commit failed");
        }

        assertThat(rows()).isZero();
        assertThat(recording.calls()).contains("rollback");
    }

    @Test
    void aFailedRollbackIsReportedAndNothingIsCommitted() throws SQLException {
        createTable();
        RecordingDataSource recording = new RecordingDataSource(database, true, false).failing("rollback");

        try (HikariDataSource pool = pool(recording);
                LogCapture log = LogCapture.attach(StudioConnection.class)) {
            StudioConnection studio = connections.open(pool, false);
            execute(studio.connection(), "insert into t values (1)");

            assertThatThrownBy(studio::close).isInstanceOf(SQLException.class).hasMessage("rollback failed");

            assertThat(activeIn(pool)).isZero();
            assertThat(recording.calls()).contains("abort").doesNotContain("commit");
            assertThat(log.events())
                    .singleElement()
                    .satisfies(event -> assertWarning(event, "roll back through the wrappers"));
        }
        // H2 rolls back when the pool closes the evicted connection on its own thread, and count(*) can be off until
        // then
        assertThat(rows()).isZero();
    }

    @Test
    void aWrapperThatFailsTheRollbackDoesNotStopIt() throws SQLException {
        createTable();
        DataSource dataSource = ProxyDataSourceBuilder.create(primary)
                .beforeMethod(context -> {
                    if ("rollback".equals(context.getMethod().getName())) {
                        throw new IllegalStateException("listener failed");
                    }
                })
                .buildProxy();

        try (LogCapture log = LogCapture.attach(StudioConnection.class)) {
            try (StudioConnection studio = connections.open(dataSource, false)) {
                execute(studio.connection(), "insert into t values (1)");
            }

            assertThat(rows()).isZero();
            assertThat(activeIn(primary)).isZero();
            assertThat(log.events())
                    .singleElement()
                    .satisfies(event -> assertWarning(event, "roll back through the wrappers"));
        }
    }

    @Test
    void anErrorOnEvictionStillReturnsTheSlot() throws SQLException {
        Error error = new AssertionError("evict broke");
        StudioConnections breaking = new StudioConnections(
                (dataSource, connection) -> {
                    throw error;
                },
                _ -> DatabaseProduct.UNKNOWN);
        StudioConnection studio = breaking.open(primary, true);

        assertThatThrownBy(studio::close).isSameAs(error);

        assertThat(activeIn(primary)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"rollback", "setAutoCommit", "setReadOnly"})
    void anErrorInAnEarlierStepStillEvictsAndCloses(String breaking) throws SQLException {
        Error error = new AssertionError(breaking + " broke");
        RecordingDataSource recording = new RecordingDataSource(database, true, false);

        try (HikariDataSource pool = pool(recording);
                LogCapture log = LogCapture.attach(StudioConnection.class)) {
            // or the pool replaces an evicted connection at once
            pool.setMinimumIdle(0);
            StudioConnection studio = connections.open(pool, true);
            recording.failing(breaking, error);

            assertThatThrownBy(studio::close).isSameAs(error);

            assertThat(activeIn(pool)).isZero();
            assertThat(pool.getHikariPoolMXBean().getIdleConnections()).isZero();
            // Hikari trips over the setting that was not restored, after it has freed the slot
            assertThat(log.events()).singleElement().satisfies(event -> assertWarning(event, "close the connection"));
        }
    }

    @Test
    void anErrorInTheRollbackAbortsTheConnection() throws SQLException {
        Error error = new AssertionError("rollback broke");
        RecordingDataSource recording = new RecordingDataSource(database, true, false).failing("rollback", error);
        StudioConnection studio = connections.open(recording, true);

        assertThatThrownBy(studio::close).isSameAs(error);

        assertThat(recording.calls()).contains("abort").endsWith("close");
        assertThat(recording.autoCommitWhenClosed()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"getMetaData", "setAutoCommit", "setReadOnly"})
    void anErrorWhileOpeningStillClosesTheConnection(String breaking) {
        Error error = new AssertionError(breaking + " broke");
        RecordingDataSource recording = new RecordingDataSource(database, true, false).failing(breaking, error);

        assertThatThrownBy(() -> connections.open(recording, true)).isSameAs(error);

        assertThat(recording.calls()).endsWith("close").containsOnlyOnce("close");
    }

    /** As Hikari does when its first connection fails, with the driver's reason inside. */
    @Test
    void anUncheckedFailureToBorrowArrivesAsAnSqlException() {
        RuntimeException failure = new IllegalStateException("Failed to initialize pool: refused");
        DataSource broken = new DelegatingDataSource(database) {
            @Override
            public Connection getConnection() {
                throw failure;
            }
        };

        assertThatThrownBy(() -> connections.open(broken, false))
                .isInstanceOf(SQLException.class)
                .hasMessage("Failed to initialize pool: refused")
                .hasCause(failure);
    }

    @Test
    void aSettingThatCannotBeRestoredSkipsNoLaterStep() throws SQLException {
        RecordingDataSource recording = new RecordingDataSource(database, true, false);

        try (LogCapture log = LogCapture.attach(StudioConnection.class)) {
            StudioConnection studio = connections.open(recording, true);
            recording.failing("setAutoCommit");
            studio.close();

            assertThat(recording.readOnlyWhenClosed()).isFalse();
            assertThat(log.events()).singleElement().satisfies(event -> assertWarning(event, "restore auto-commit"));
        }
    }

    @Test
    void aFailedEvictionStillClosesTheConnection() throws SQLException {
        RecordingDataSource recording = new RecordingDataSource(database, true, false);
        StudioConnections failingToEvict = new StudioConnections(
                (dataSource, connection) -> {
                    throw new IllegalStateException("evict failed");
                },
                _ -> DatabaseProduct.UNKNOWN);

        try (LogCapture log = LogCapture.attach(StudioConnection.class)) {
            failingToEvict.open(recording, true).close();

            assertThat(recording.calls()).endsWith("close");
            assertThat(log.events()).singleElement().satisfies(event -> assertWarning(event, "evict the connection"));
        }
    }

    @ParameterizedTest
    @CsvSource(
            nullValues = "nothing",
            value = {
                "getMetaData, nothing",
                "getAutoCommit, nothing",
                "setAutoCommit, restore auto-commit",
                "setReadOnly, restore read-only"
            })
    void aConnectionThatCannotBePreparedIsClosed(String failing, @Nullable String notRestored) {
        RecordingDataSource recording = new RecordingDataSource(database, true, false).failing(failing);

        try (LogCapture log = LogCapture.attach(StudioConnection.class)) {
            assertThatThrownBy(() -> connections.open(recording, true))
                    .isInstanceOf(SQLException.class)
                    .hasMessage(failing + " failed");

            assertThat(recording.calls()).endsWith("close").containsOnlyOnce("close");
            if (notRestored == null) {
                assertThat(log.events()).isEmpty();
            } else {
                assertThat(log.events()).singleElement().satisfies(event -> assertWarning(event, notRestored));
            }
        }
    }

    @ParameterizedTest
    @EnumSource
    void anExhaustedPoolIsReportedInItsOwnWords(Wrapping wrapping) throws SQLException {
        primary.setConnectionTimeout(250);
        try (Connection borrowed = primary.getConnection()) {
            assertThat(borrowed.isClosed()).isFalse();

            assertThatThrownBy(() -> connections.open(wrapping.around(primary, readOnly), true))
                    .isInstanceOf(SQLTransientConnectionException.class)
                    .hasMessageContaining("Connection is not available, request timed out");
        }
    }

    @Test
    void ddlCommitsIsWhatTheDriverSays() throws SQLException {
        try (StudioConnection studio = connections.open(primary, true)) {
            assertThat(studio.ddlCommits())
                    .isEqualTo(studio.connection().getMetaData().dataDefinitionCausesTransactionCommit())
                    .isTrue();
        }
    }

    /** A driver that wraps another one, such as P6Spy's, has a URL of its own and reports the database behind it. */
    @ParameterizedTest
    @CsvSource({
        "jdbc:p6spy:mysql://localhost/orders, MySQL, MYSQL",
        "jdbc:aws-wrapper:mysql://localhost/orders, MySQL, MYSQL",
        "jdbc:p6spy:mariadb://localhost/orders, MariaDB, MARIADB",
        "jdbc:p6spy:sqlserver://localhost, Microsoft SQL Server, SQLSERVER",
        "jdbc:aws-wrapper:postgresql://localhost/orders, PostgreSQL, POSTGRESQL",
        "jdbc:other://localhost/orders, Other, UNKNOWN",
        "jdbc:mariadb://localhost/orders, MySQL, MARIADB"
    })
    void theProductBehindAnUnknownUrlIsWhatTheDriverReports(String url, String reported, DatabaseProduct product)
            throws SQLException {
        try (StudioConnection studio =
                connections.open(new RecordingDataSource(database, true, false).reporting(url, reported), true)) {
            assertThat(studio.product()).isEqualTo(product);
        }
    }

    @Test
    void anApplicationWithoutTheWrapperLibrariesGetsAConnection() throws Exception {
        try (URLClassLoader reduced = ReducedClassPath.without("datasource-proxy-", "spring-jdbc-", "HikariCP-")) {
            for (String wrapper : List.of(
                    "net.ttddyy.dsproxy.proxy.ProxyJdbcObject",
                    "org.springframework.jdbc.datasource.ConnectionProxy",
                    "com.zaxxer.hikari.HikariDataSource")) {
                assertThat(ClassUtils.isPresent(wrapper, reduced)).as(wrapper).isFalse();
            }
            Class<?> type = reduced.loadClass(StudioConnections.class.getName());
            BiConsumer<DataSource, Connection> neverEvicts = (dataSource, connection) -> {};
            Object isolated =
                    type.getConstructor(BiConsumer.class, Function.class).newInstance(neverEvicts, Function.identity());
            RecordingDataSource recording = new RecordingDataSource(database, true, false);

            Object studio =
                    type.getMethod("open", DataSource.class, boolean.class).invoke(isolated, recording, true);
            ((AutoCloseable) studio).close();

            assertThat(recording.autoCommitWhenClosed()).isTrue();
        }
    }

    private static void assertWarning(ILoggingEvent event, String step) {
        assertThat(event.getLevel()).isEqualTo(Level.WARN);
        assertThat(event.getFormattedMessage())
                .startsWith("SQL Studio could not " + step)
                .matches(DriverFailureTest.NO_MESSAGE);
    }

    private void createTable() throws SQLException {
        try (Connection connection = database.getConnection()) {
            execute(connection, "create table t (id int)");
        }
    }

    private @Nullable Integer rows() throws SQLException {
        try (Connection connection = database.getConnection()) {
            return queryInt(connection, "select count(*) from t");
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static @Nullable Integer queryInt(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            ResultSets.assertHasRow(result);
            return result.getObject(1, Integer.class);
        }
    }

    private static int activeIn(HikariDataSource pool) {
        return pool.getHikariPoolMXBean().getActiveConnections();
    }

    private static JdbcDataSource database() {
        JdbcDataSource database = new JdbcDataSource();
        database.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return database;
    }

    private static HikariDataSource pool(DataSource database) {
        HikariDataSource pool = new SettledHikariDataSource();
        pool.setDataSource(database);
        pool.setMaximumPoolSize(1);
        pool.setConnectionTimeout(1000);
        return pool;
    }

    /** Routes to the first pool until told otherwise, as a tenant key does between two calls. */
    private static final class SwitchingDataSource extends AbstractRoutingDataSource {

        private boolean useSecond;

        SwitchingDataSource(DataSource first, DataSource second) {
            setTargetDataSources(Map.of(false, first, true, second));
            afterPropertiesSet();
        }

        @Override
        protected Object determineCurrentLookupKey() {
            return useSecond;
        }
    }
}
