package org.peekaboot.backend.sqlstudio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.h2.jdbcx.JdbcDataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.sqlstudio.RunResult.Cell;
import org.peekaboot.backend.sqlstudio.RunResult.Column;
import org.peekaboot.backend.sqlstudio.RunResult.Outcome;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.SettledHikariDataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

class StatementRunnerTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final JdbcDataSource database = new JdbcDataSource();
    private final HikariDataSource pool = new SettledHikariDataSource();
    private final RunningStatements running = new RunningStatements();
    private final StatementRunner runner = runner(TIMEOUT);

    @BeforeEach
    void createDatabase() throws SQLException {
        database.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        pool.setDataSource(database);
        // one slot, so a lost one or a second borrower shows at once
        pool.setMaximumPoolSize(1);
        pool.setConnectionTimeout(5_000);
        execute("create table t (id int)");
        execute("create alias pause for \"" + Gate.class.getName() + ".pause\"");
        Gate.reset();
    }

    @AfterEach
    void closePool() {
        Gate.open();
        pool.close();
    }

    @Test
    void aQueryGivesItsRows() throws SQLException {
        RunResult result = run("select 1 as a, 'x' as a;", false);

        assertThat(result.columns()).containsExactly(new Column("A", "INTEGER"), new Column("A", "CHARACTER VARYING"));
        assertThat(result.rows()).containsExactly(List.of(new Cell("1", false, null), new Cell("x", false, null)));
        assertThat(result.updateCount()).isNull();
        assertThat(result.outcome()).isEqualTo(Outcome.READ);
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void aLongResultIsCutAtAThousandRows() throws SQLException {
        RunResult result = run("select x from system_range(1, 1500)", false);

        assertThat(result.rows()).hasSize(1_000);
        assertThat(result.moreRows()).isTrue();
    }

    @Test
    void anInsertIsRolledBack() throws SQLException {
        RunResult result = run("insert into t values (1)", false);

        assertThat(result.updateCount()).isEqualTo(1);
        assertThat(result.outcome()).isEqualTo(Outcome.ROLLED_BACK);
        assertThat(result.columns()).isEmpty();
        assertThat(result.rows()).isEmpty();
        assertThat(rows()).isZero();
    }

    @Test
    void aCommittedInsertStays() throws SQLException {
        RunResult result = run("insert into t values (1)", true);

        assertThat(result.updateCount()).isEqualTo(1);
        assertThat(result.outcome()).isEqualTo(Outcome.COMMITTED);
        assertThat(rows()).isEqualTo(1);
    }

    /**
     * A change on SQL Server would be done only up to the row limit, and an unknown product may be one. A query that
     * is to be committed may call a function that changes a row for each it reads.
     */
    @ParameterizedTest
    @CsvSource({
        "jdbc:h2:mem:x, select id from t, false, true",
        "jdbc:h2:mem:x, select id from t, true, false",
        "jdbc:h2:mem:x, insert into t values (1), false, false",
        "jdbc:sqlserver://host, select id from t, false, false",
        "jdbc:unknown:x, select id from t, false, false"
    })
    void aRowLimitIsSetOnlyWhereItCannotCutAChange(String url, String sql, boolean commit, boolean limited)
            throws SQLException {
        List<String> settings = new CopyOnWriteArrayList<>();

        runner.run("a", "db", reportingUrl(recordingSettings(settings), url), sql, commit);

        assertThat(settings.contains("setMaxRows[1001]")).isEqualTo(limited);
        assertThat(settings).contains("setQueryTimeout[30]", "setFetchSize[50]");
    }

    /** Closing a result reads what is left of it, which without a row limit is the whole table. */
    @ParameterizedTest
    @CsvSource({
        "jdbc:sqlserver://host, 1001, false, true",
        "jdbc:sqlserver://host, 1000, false, false",
        "jdbc:sqlserver://host, 1001, true, false",
        "jdbc:unknown:x, 1001, false, false",
        "jdbc:h2:mem:x, 1001, false, false"
    })
    void anUnlimitedResultIsCancelledBeforeItIsClosed(String url, int rows, boolean commit, boolean cancelled)
            throws SQLException {
        List<String> calls = new CopyOnWriteArrayList<>();
        DataSource recording = ProxyDataSourceBuilder.create(pool)
                .proxyResultSet()
                .beforeMethod(context -> {
                    if (context.getTarget() instanceof Statement || context.getTarget() instanceof ResultSet) {
                        calls.add(context.getMethod().getName());
                    }
                })
                .buildProxy();

        RunResult result = runner.run(
                "a", "db", reportingUrl(recording, url), "select x from system_range(1, " + rows + ")", commit);

        assertThat(result.rows()).hasSize(1_000);
        assertThat(calls.contains("cancel")).isEqualTo(cancelled);
        if (cancelled) {
            assertThat(calls).containsSubsequence("cancel", "close");
        }
    }

    @ParameterizedTest
    @CsvSource({"PT0.5S, 1", "PT1S, 1", "PT1.5S, 2", "PT0S, 1", "P100D, 2147483"})
    void aTimeoutReachesTheDriverInSecondsItCanCount(Duration timeout, int seconds) throws SQLException {
        List<String> settings = new CopyOnWriteArrayList<>();

        runner(timeout).count("a", "db", recordingSettings(settings), "select 1");

        assertThat(settings).contains("setQueryTimeout[" + seconds + "]");
    }

    @Test
    void aStatementPastTheTimeoutTimesOut() throws SQLException {
        assertThatThrownBy(() -> runner(Duration.ofSeconds(1))
                        .run("a", "db", pool, "select sum(x) from system_range(1, 1000000000000)", false))
                .isInstanceOf(StatementTimedOutException.class);

        assertTheNextRunWorks();
    }

    @ParameterizedTest
    @ValueSource(strings = {"insert into t values (1); insert into t values (2)", "drop table t", "commit"})
    void aRefusedStatementDoesNotRun(String sql) throws SQLException {
        assertThatThrownBy(() -> run(sql, false)).isInstanceOf(StatementRefusedException.class);

        assertThat(rows()).isZero();
        assertTheNextRunWorks();
    }

    @Test
    void aStatementThatMayNotRollBackRunsWithACommit() throws SQLException {
        RunResult created = run("create table u (id int)", true);
        assertThat(created.outcome()).isEqualTo(Outcome.COMMITTED);
        assertThat(created.updateCount()).as("DDL counts no rows").isEqualTo(-1);

        assertThat(run("select * from u", false).rows()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "H2, select 1; select 2, false",
        "H2, commit, true",
        "H2, vacuum, false",
        "H2, create table u (id int), false",
        "MYSQL, create table u (id int), false",
        "MARIADB, create table u (id int), false",
        "POSTGRESQL, select 1; select 2, true",
    })
    void aRefusalNeedsNoConnectionWhereTheProductIsKnown(DatabaseProduct product, String sql, boolean commit) {
        RecordingDataSource recording = new RecordingDataSource(database, true, false);
        StatementRunner knowing = runner(running, TIMEOUT, product);

        assertThatThrownBy(() -> knowing.run("a", "db", recording, sql, commit))
                .isInstanceOf(StatementRefusedException.class);
        assertThatThrownBy(() -> knowing.count("a", "db", recording, "delete from t"))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessage("Only the rows of a SELECT or WITH statement can be counted.");

        assertThat(recording.calls()).isEmpty();
    }

    @Test
    void aStatementRunsWhereTheProductIsKnown() throws SQLException {
        StatementRunner knowing = runner(running, TIMEOUT, DatabaseProduct.H2);

        assertThat(knowing.run("a", "db", pool, "create table u (id int)", true).outcome())
                .isEqualTo(Outcome.COMMITTED);
        assertThat(knowing.count("a", "db", pool, "select * from u")).isZero();
    }

    @Test
    void aSecondStatementIsRefusedWithoutAskingForAConnection() throws Exception {
        CompletableFuture<RunResult> first = inBackground("a", "select pause()");
        Gate.awaitEntered();

        // with its one slot taken, the pool would answer with its own exception
        assertThatThrownBy(() -> run("select 1", false)).isInstanceOf(StudioBusyException.class);
        assertThatThrownBy(() -> runner.count("b", "db", pool, "select 1")).isInstanceOf(StudioBusyException.class);

        Gate.open();
        assertThat(first.get(10, TimeUnit.SECONDS).rows()).hasSize(1);
        assertTheNextRunWorks();
    }

    @Test
    void aCancelledStatementIsRolledBackEvenWithACommit() throws Exception {
        CompletableFuture<RunResult> cancelled = inBackground("a", "insert into t select pause()");
        Gate.awaitEntered();

        assertThat(running.cancel("a")).isTrue();
        Gate.open();

        assertThat(cancelled)
                .failsWithin(Duration.ofSeconds(10))
                .withThrowableThat()
                .havingCause()
                .isInstanceOf(StatementCancelledException.class);
        assertThat(rows()).isZero();
        assertThat(running.cancel("a")).isFalse();
        assertTheNextRunWorks();
    }

    @Test
    void aCancelDuringTheCommitIsRefused() throws SQLException {
        List<Boolean> accepted = new CopyOnWriteArrayList<>();
        DataSource cancelling = ProxyDataSourceBuilder.create(pool)
                .beforeMethod(context -> {
                    if (context.getMethod().getName().equals("commit")) {
                        accepted.add(running.cancel("a"));
                    }
                })
                .buildProxy();

        RunResult result = runner.run("a", "db", cancelling, "insert into t values (1)", true);

        assertThat(accepted).containsExactly(false);
        assertThat(result.outcome()).isEqualTo(Outcome.COMMITTED);
        assertThat(rows()).isEqualTo(1);
    }

    /** At every call to the driver, the commit included, the answer says what the table holds then. */
    @Test
    void aShutdownDuringACommittingRunIsAnsweredTruthfully() throws SQLException {
        List<Boolean> committed = new ArrayList<>();
        AtomicInteger callsLeft = new AtomicInteger();
        do {
            int before = rows();
            RunningStatements ending = new RunningStatements();
            callsLeft.set(committed.size());
            DataSource shuttingDown = ProxyDataSourceBuilder.create(pool)
                    .beforeMethod(context -> {
                        if (callsLeft.getAndDecrement() == 0) {
                            ending.shutDown();
                        }
                    })
                    .buildProxy();
            committed.add(commits(runner(ending, TIMEOUT), shuttingDown));

            assertThat(rows() - before)
                    .as("shutdown at call %s", committed.size())
                    .isEqualTo(committed.getLast() ? 1 : 0);
        } while (callsLeft.get() < 0);

        assertThat(committed)
                .startsWith(false, false, false)
                .endsWith(true, true)
                .isSorted();
    }

    private static boolean commits(StatementRunner runner, DataSource dataSource) throws SQLException {
        try {
            return runner.run("a", "db", dataSource, "insert into t values (1)", true)
                            .outcome()
                    == Outcome.COMMITTED;
        } catch (StatementCancelledException _) {
            return false;
        }
    }

    @Test
    void aStatementCancelledWhileItWaitsForAConnectionNeverRuns() throws Exception {
        CompletableFuture<RunResult> waiting;
        try (Connection _ = pool.getConnection()) {
            waiting = inBackground("a", "insert into t select pause()");
            // the run claims its data source before it asks for the connection
            while (!running.cancel("a")) {
                Thread.onSpinWait();
            }
        }

        assertThat(waiting)
                .failsWithin(Duration.ofSeconds(10))
                .withThrowableThat()
                .havingCause()
                .isInstanceOf(StatementCancelledException.class);
        assertThat(Gate.wasEntered()).isFalse();
        assertTheNextRunWorks();
    }

    @Test
    void aFailedStatementShowsTheDriversError() throws SQLException {
        assertThatThrownBy(() -> run("select * from missing", false))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("Table \"MISSING\" not found")
                .extracting(failure -> ((SQLException) failure).getSQLState())
                .isEqualTo("42S02");

        assertTheNextRunWorks();
    }

    @ParameterizedTest
    @ValueSource(strings = {"23505", "40001", "P0001"})
    void aCommitTheDatabaseRefusesKeepsItsOwnMessage(String sqlState) throws SQLException {
        SQLException refused = new SQLException("refused", sqlState);

        assertThatThrownBy(() -> runner.run("a", "db", failing("commit", refused), "insert into t values (1)", true))
                .isSameAs(refused);

        assertThat(rows()).isZero();
        assertTheNextRunWorks();
    }

    static Stream<Throwable> failuresThatSayNothing() {
        return Stream.of(
                new SQLException("Communications link failure", "08007"),
                new SQLException("terminating connection due to administrator command", "57P01"),
                new SQLException("statement completion unknown", "40003"),
                new SQLRecoverableException("socket closed", "66000"),
                new SQLException("got error during commit", "HY000"),
                new SQLException("could not write", "58030"),
                new SQLException("internal", "XX000"),
                new SQLException("closed"),
                new IllegalStateException("driver broke"));
    }

    @ParameterizedTest
    @MethodSource("failuresThatSayNothing")
    void aCommitThatMayHaveWorkedSaysSo(Throwable failure) throws SQLException {
        assertThatThrownBy(() -> runner.run("a", "db", failing("commit", failure), "insert into t values (1)", true))
                .isInstanceOf(OutcomeUnknownException.class)
                .hasMessage(
                        "The database gave no clear answer, so the change may or may not have been committed. Check the"
                                + " data before you run it again. The driver said: " + failure.getMessage())
                .hasCause(failure);

        assertTheNextRunWorks();
    }

    /** H2 commits DDL by itself, as MySQL does. */
    @Test
    void aConnectionLostDuringDdlMayHaveCommittedIt() throws SQLException {
        assertThatThrownBy(() -> runner.run("a", "db", failingAfterQuery("08S01"), "create table u (id int)", true))
                .isInstanceOf(OutcomeUnknownException.class);
        assertThatThrownBy(() -> runner.run("a", "db", failingAfterQuery("HY000"), "create table v (id int)", true))
                .isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> runner.run("a", "db", failingAfterQuery("08S01"), "insert into t values (1)", true))
                .isInstanceOf(SQLException.class);
    }

    @Test
    void aCancelledDdlMayHaveTakenEffect() throws SQLException {
        assertThatThrownBy(() -> runner.run("a", "db", cancellingAfterQuery("a"), "create table u (id int)", true))
                .isInstanceOf(StatementCancelledException.class)
                .hasMessage("The statement was cancelled. It may have taken effect all the same, because the database"
                        + " can commit it by itself.");
        assertThatThrownBy(() -> runner.run("a", "db", cancellingAfterQuery("a"), "insert into t values (1)", true))
                .isInstanceOf(StatementCancelledException.class)
                .hasMessage("The statement was cancelled.");

        assertThat(rows()).isZero();
        assertTheNextRunWorks();
    }

    /** H2 stands in for a MySQL that rolls back and cannot tell what stayed. */
    @Test
    void aChangeWhoseRollbackCannotBeCheckedSaysThatItMayHaveStayed() throws SQLException {
        RecordingDataSource mySql =
                new RecordingDataSource(database, true, false).reporting("jdbc:mysql://localhost/x", "MySQL");

        assertThatThrownBy(() -> runner.run("a", "db", mySql, "insert into t values (1)", false))
                .isInstanceOf(ChangeStayedException.class)
                .hasMessage("SQL Studio could not check the rollback. If the table does not take part in transactions,"
                        + " such as a MyISAM table, what the statement had changed stayed.")
                .hasCauseInstanceOf(SQLException.class);
        assertThatThrownBy(() -> runner.run("a", "db", mySql, "insert into t values ('x')", true))
                .isInstanceOf(ChangeStayedException.class)
                .cause()
                .hasMessageContaining("Data conversion error");
        assertThat(runner.run("a", "db", mySql, "select 1", false).outcome()).isEqualTo(Outcome.READ);

        assertThat(rows()).isZero();
        assertThat(mySql.calls()).endsWith("rollback", "setAutoCommit", "setReadOnly", "close");
        assertThat(mySql.autoCommitWhenClosed()).isTrue();
    }

    @Test
    void anotherDatabaseIsAskedForNoMoreThanTheStatement() throws SQLException {
        RecordingDataSource h2 = new RecordingDataSource(database, true, false);

        runner.run("a", "db", h2, "insert into t values (1)", false);
        assertThatThrownBy(() -> runner.run("a", "db", h2, "insert into t values ('x')", false))
                .isInstanceOf(SQLException.class);

        assertThat(h2.calls())
                .filteredOn(call -> List.of("createStatement", "rollback").contains(call))
                .containsExactly("createStatement", "rollback", "createStatement", "rollback");
    }

    @Test
    void aFailedRollbackIsNeverReportedAsRolledBack() throws SQLException {
        RecordingDataSource failing = new RecordingDataSource(database, true, false).failing("rollback");

        try (LogCapture log = LogCapture.attach(StudioConnection.class)) {
            assertThatThrownBy(() -> runner.run("a", "db", failing, "insert into t values (1)", false))
                    .isInstanceOf(SQLException.class)
                    .hasMessage("rollback failed");

            assertThat(log.events()).hasSize(1);
        }
        assertTheNextRunWorks();
    }

    @Test
    void anExhaustedPoolIsReportedInItsOwnWords() throws SQLException {
        pool.setConnectionTimeout(250);
        try (Connection _ = pool.getConnection()) {
            assertThatThrownBy(() -> run("select 1", false))
                    .isInstanceOf(SQLTransientConnectionException.class)
                    .hasMessageContaining("Connection is not available, request timed out");
        }

        assertTheNextRunWorks();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "select x from system_range(1, 1500)",
                "with r as (select x from system_range(1, 1500)) select * from r;",
                "select x from system_range(1, 1500) -- all of them"
            })
    void allRowsAreCounted(String sql) throws SQLException {
        assertThat(runner.count("a", "db", pool, sql)).isEqualTo(1_500);
    }

    @ParameterizedTest
    @ValueSource(strings = {"insert into t values (1)", "values (1)", "drop table t"})
    void onlyASelectIsCounted(String sql) throws SQLException {
        assertThatThrownBy(() -> runner.count("a", "db", pool, sql))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessage("Only the rows of a SELECT or WITH statement can be counted.");

        assertThat(rows()).isZero();
    }

    @Test
    void aCountRunsReadOnly() throws SQLException {
        RecordingDataSource recording = new RecordingDataSource(database, true, false);

        runner.run("a", "db", recording, "select 1", false);
        assertThat(recording.calls()).endsWith("close").doesNotContain("commit");
        int readOnlyCallsOfARun = Collections.frequency(recording.calls(), "setReadOnly");
        recording.calls().clear();
        runner.count("a", "db", recording, "select 1");

        assertThat(recording.calls()).contains("rollback").doesNotContain("commit");
        assertThat(Collections.frequency(recording.calls(), "setReadOnly")).isEqualTo(readOnlyCallsOfARun + 1);
    }

    /** MySQL's cancel opens a connection, and Hikari gives up the running one when that fails. */
    @ParameterizedTest
    @EnumSource
    void aStalledStatementEndsThoughTheCancelFails(StudioConnectionsTest.Wrapping wrapping) throws Exception {
        assertAStalledStatementEnds(wrapping, TIMEOUT, true, StatementCancelledException.class, () -> {
            throw new SQLException("Too many connections", "08004");
        });
    }

    @ParameterizedTest
    @EnumSource
    void aStalledStatementEndsThoughTheCancelHangs(StudioConnectionsTest.Wrapping wrapping) throws Exception {
        CountDownLatch hanging = new CountDownLatch(1);

        assertAStalledStatementEnds(
                wrapping, TIMEOUT, true, StatementCancelledException.class, () -> hanging.await(20, TimeUnit.SECONDS));

        hanging.countDown();
    }

    @ParameterizedTest
    @EnumSource
    void aStalledStatementEndsAfterItsTimeout(StudioConnectionsTest.Wrapping wrapping) throws Exception {
        assertAStalledStatementEnds(
                wrapping, Duration.ofSeconds(1), false, StatementTimedOutException.class, () -> null);
    }

    private void assertAStalledStatementEnds(
            StudioConnectionsTest.Wrapping wrapping,
            Duration timeout,
            boolean cancel,
            Class<? extends Exception> expected,
            Callable<?> driversCancel)
            throws Exception {
        StallingDataSource driver = new StallingDataSource(database, driversCancel);
        RunningStatements impatient = new RunningStatements(Duration.ofMillis(100));
        StatementRunner runner = runner(impatient, timeout);
        try (HikariDataSource stalling = new SettledHikariDataSource();
                LogCapture runningLog = LogCapture.attach(RunningStatements.class);
                LogCapture studioLog = LogCapture.attach(StudioConnection.class);
                LogCapture hikariLog = LogCapture.attach("com.zaxxer.hikari", null)) {
            stalling.setDataSource(driver);
            stalling.setMaximumPoolSize(1);
            DataSource wrapped = wrapping.around(stalling, pool);
            CompletableFuture<Void> run = CompletableFuture.runAsync(() -> assertThatThrownBy(
                            () -> runner.run("a", "stalling", wrapped, StallingDataSource.STALLING, false))
                    .isInstanceOf(expected));
            assertThat(driver.stalled().await(10, TimeUnit.SECONDS)).isTrue();

            if (cancel) {
                assertThat(impatient.cancel("a")).isTrue();
            }

            assertThat(run).succeedsWithin(Duration.ofSeconds(8));
            assertThat(stalling.getHikariPoolMXBean().getActiveConnections()).isZero();
            assertThat(driver.calls()).contains("abort").doesNotContain("commit");
            assertThat(runner.run("next", "stalling", wrapped, "select 1", false)
                            .rows())
                    .hasSize(1);
            await().untilAsserted(() -> assertThat(driver.open())
                    .isEqualTo(stalling.getHikariPoolMXBean().getTotalConnections()));
            // a lazy proxy says nothing about the rollback on a closed connection, only what comes after it fails
            assertThat(studioLog.events())
                    .isNotEmpty()
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .allMatch(message -> message.startsWith("SQL Studio could not"));
            assertThat(runningLog.events()).hasSizeLessThanOrEqualTo(1);
            assertThat(hikariLog.events())
                    .filteredOn(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
                    .singleElement()
                    .satisfies(event -> assertThat(event.getFormattedMessage()).contains("marked as broken"));
        }
    }

    private void assertTheNextRunWorks() throws SQLException {
        assertThat(run("select 1", false).rows()).hasSize(1);
        assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
    }

    private StatementRunner runner(Duration timeout) {
        return runner(running, timeout);
    }

    private static StatementRunner runner(RunningStatements running, Duration timeout) {
        return runner(running, timeout, DatabaseProduct.UNKNOWN);
    }

    /** {@code known}: what the pool says before it gives a connection. */
    private static StatementRunner runner(RunningStatements running, Duration timeout, DatabaseProduct known) {
        return new StatementRunner(new StudioConnections(new HikariPoolInfo()::evict, _ -> known), running, timeout);
    }

    private RunResult run(String sql, boolean commit) throws SQLException {
        return runner.run("next", "db", pool, sql, commit);
    }

    private CompletableFuture<RunResult> inBackground(String id, String sql) {
        CompletableFuture<RunResult> result = new CompletableFuture<>();
        Thread.ofPlatform().daemon().start(() -> {
            try {
                result.complete(runner.run(id, "db", pool, sql, true));
            } catch (SQLException | RuntimeException | Error e) {
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    private DataSource failing(String method, Throwable failure) {
        return new RecordingDataSource(database, true, false).failing(method, failure);
    }

    private DataSource cancellingAfterQuery(String id) {
        return ProxyDataSourceBuilder.create(pool)
                .afterQuery((execution, queries) -> running.cancel(id))
                .buildProxy();
    }

    private DataSource failingAfterQuery(String sqlState) {
        return new DelegatingDataSource(pool) {
            @Override
            public Connection getConnection() throws SQLException {
                return intercepting(Connection.class, super.getConnection(), (method, answer) -> {
                    return method.equals("createStatement")
                            ? intercepting(Statement.class, (Statement) answer, (name, result) -> {
                                if (name.equals("execute")) {
                                    throw new SQLException("lost", sqlState);
                                }
                                return result;
                            })
                            : answer;
                });
            }
        };
    }

    private static DataSource reportingUrl(DataSource dataSource, String url) {
        return new DelegatingDataSource(dataSource) {
            @Override
            public Connection getConnection() throws SQLException {
                return intercepting(
                        Connection.class,
                        super.getConnection(),
                        (method, answer) -> method.equals("getMetaData")
                                ? intercepting(
                                        DatabaseMetaData.class,
                                        (DatabaseMetaData) answer,
                                        (name, value) -> name.equals("getURL") ? url : value)
                                : answer);
            }
        };
    }

    @FunctionalInterface
    private interface Interceptor {
        @Nullable
        Object after(String method, @Nullable Object answer) throws SQLException;
    }

    private static <T> T intercepting(Class<T> type, T target, Interceptor interceptor) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            try {
                return interceptor.after(method.getName(), method.invoke(target, args));
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }));
    }

    private DataSource recordingSettings(List<String> settings) {
        return ProxyDataSourceBuilder.create(pool)
                .beforeMethod(context -> {
                    String name = context.getMethod().getName();
                    if (context.getTarget() instanceof Statement && name.startsWith("set")) {
                        settings.add(name + Arrays.toString(context.getMethodArgs()));
                    }
                })
                .buildProxy();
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
            result.next();
            return result.getInt(1);
        }
    }

    /** Called from SQL: holds the statement until the test opens it. */
    public static final class Gate {

        private static volatile CountDownLatch entered = new CountDownLatch(1);
        private static volatile CountDownLatch opened = new CountDownLatch(1);

        private Gate() {}

        public static int pause() throws InterruptedException {
            entered.countDown();
            if (!opened.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("never opened");
            }
            return 1;
        }

        static void reset() {
            entered = new CountDownLatch(1);
            opened = new CountDownLatch(1);
        }

        static void awaitEntered() throws InterruptedException {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        }

        static boolean wasEntered() {
            return entered.getCount() == 0;
        }

        static void open() {
            opened.countDown();
        }
    }
}
