package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.sqlstudio.ChangeStayedException;
import org.peekaboot.backend.sqlstudio.CheckedStatement;
import org.peekaboot.backend.sqlstudio.OutcomeUnknownException;
import org.peekaboot.backend.sqlstudio.RunResult;
import org.peekaboot.backend.sqlstudio.RunResult.Cell;
import org.peekaboot.backend.sqlstudio.RunResult.Column;
import org.peekaboot.backend.sqlstudio.RunResult.Outcome;
import org.peekaboot.backend.sqlstudio.RunningStatements;
import org.peekaboot.backend.sqlstudio.SqlCall;
import org.peekaboot.backend.sqlstudio.StatementCancelledException;
import org.peekaboot.backend.sqlstudio.StatementKind;
import org.peekaboot.backend.sqlstudio.StatementRefusedException;
import org.peekaboot.backend.sqlstudio.StatementRunner;
import org.peekaboot.backend.sqlstudio.StatementTimedOutException;
import org.peekaboot.backend.sqlstudio.StudioConnection;
import org.peekaboot.backend.sqlstudio.StudioConnections;
import org.peekaboot.backend.sqlstudio.plan.Finding;
import org.peekaboot.backend.sqlstudio.plan.FindingType;
import org.peekaboot.backend.sqlstudio.plan.MySqlPlanReader;
import org.peekaboot.backend.sqlstudio.plan.PlanCall;
import org.peekaboot.backend.sqlstudio.plan.PlanReaders;
import org.peekaboot.backend.sqlstudio.plan.PostgresPlanReader;
import org.peekaboot.backend.sqlstudio.plan.RawPlanReader;
import org.peekaboot.backend.sqlstudio.plan.StatementExplainer;
import org.peekaboot.backend.sqlstudio.plan.StatementPlan;
import org.peekaboot.backend.sqlstudio.web.StudioDataSources;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.ResultSets;
import org.peekaboot.testsupport.SettledHikariDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** SQL Studio on the engines whose drivers cancel, time out, roll back and name types in their own ways. */
@StartsContainers
class SqlStudioDatabasesIT {

    /** The two seconds a driver has to end a statement before its connection is aborted, and some for a slow host. */
    private static final Duration ENDS_WITHIN = Duration.ofSeconds(8);

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES);

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(TestImages.MYSQL);

    /** Writes its plans in another version of the format than 9.7 unless it is told to. */
    @Container
    static final MySQLContainer MYSQL_84 = new MySQLContainer(TestImages.MYSQL_8_4);

    @Container
    static final MySQLContainer MARIADB =
            new MySQLContainer(DockerImageName.parse(TestImages.MARIADB).asCompatibleSubstituteFor("mysql"));

    enum Engine {
        POSTGRESQL(
                "select pg_sleep(5)",
                "select pg_terminate_backend(pid) from pg_stat_activity where usename = current_user"
                        + " and backend_type = 'client backend' and pid <> pg_backend_pid()",
                "select count(*) from pg_stat_activity where usename = current_user"
                        + " and backend_type = 'client backend' and pid <> pg_backend_pid()",
                "select count(*) from pg_stat_activity where query like 'select pg_sleep%' and state = 'active'",
                "select repeat('x', 20000), pg_sleep(case when x > 60 then 30 else 0 end) from generate_series(1, 100) x",
                "select count(*) from pg_stat_activity where query like 'select repeat%' and wait_event = 'PgSleep'") {
            @Override
            JdbcDatabaseContainer<?> container() {
                return POSTGRES;
            }
        },
        MYSQL(
                "select sleep(5)",
                "select concat('kill ', id) from information_schema.processlist"
                        + " where user = substring_index(current_user(), '@', 1) and id <> connection_id()",
                "select count(*) from information_schema.processlist"
                        + " where user = substring_index(current_user(), '@', 1) and id <> connection_id()",
                "select count(*) from information_schema.processlist where info like 'select sleep%'",
                "with recursive r (x) as (select 1 union all select x + 1 from r where x < 100)"
                        + " select repeat('x', 20000), sleep(if(x > 60, 30, 0)) from r",
                "select count(*) from information_schema.processlist"
                        + " where info like 'with recursive%' and state = 'User sleep'") {
            @Override
            JdbcDatabaseContainer<?> container() {
                return SqlStudioDatabasesIT.MYSQL;
            }
        };

        private final String sleep;
        private final String killOthers;
        private final String countOthers;
        private final String countSleeping;

        /** Its first rows come at once, the later ones when nobody waits for them any more. */
        private final String stallAfterFirstRows;

        private final String countStalled;

        Engine(
                String sleep,
                String killOthers,
                String countOthers,
                String countSleeping,
                String stallAfterFirstRows,
                String countStalled) {
            this.sleep = sleep;
            this.killOthers = killOthers;
            this.countOthers = countOthers;
            this.countSleeping = countSleeping;
            this.stallAfterFirstRows = stallAfterFirstRows;
            this.countStalled = countStalled;
        }

        abstract JdbcDatabaseContainer<?> container();

        Connection connect() throws SQLException {
            return SqlStudioDatabasesIT.connect(container());
        }
    }

    enum MySqlVersion {
        MYSQL_9_7,
        MYSQL_8_4;

        MySQLContainer container() {
            return this == MYSQL_9_7 ? MYSQL : MYSQL_84;
        }
    }

    /** The servers with tables that keep a change whatever becomes of its transaction. */
    enum NonTransactional {
        MYSQL,
        MARIADB;

        MySQLContainer container() {
            return this == MYSQL ? SqlStudioDatabasesIT.MYSQL : SqlStudioDatabasesIT.MARIADB;
        }

        /** {@code m} holds one row and takes no part in transactions, {@code i} is empty and does. */
        void createTables() throws SQLException {
            execute(container(), "drop table if exists m, i");
            execute(container(), "create table m (id int primary key) engine = MyISAM");
            execute(container(), "create table i (id int primary key)");
            execute(container(), "insert into m values (1)");
        }
    }

    private final Map<Engine, HikariDataSource> pools = new EnumMap<>(Engine.class);
    private final RunningStatements running = new RunningStatements();
    private final HikariPoolInfo hikari = new HikariPoolInfo();
    private final StudioConnections connections =
            new StudioConnections(hikari::evict, new StudioDataSources(Map.of(), hikari)::productOf);
    private final StatementRunner runner = runner(Duration.ofSeconds(30));

    @BeforeEach
    void createTables() throws SQLException {
        for (Engine engine : Engine.values()) {
            execute(engine, "drop table if exists u");
            execute(engine, "drop table if exists t");
            execute(engine, "create table t (id int)");
        }
    }

    @AfterEach
    void closeConnections() {
        pools.values().forEach(HikariDataSource::close);
        // a server notices an aborted connection only when it next writes to it
        pools.keySet().forEach(SqlStudioDatabasesIT::killOthers);
    }

    @ParameterizedTest
    @EnumSource
    void anInsertIsRolledBackUnlessItIsCommitted(Engine engine) throws SQLException {
        RunResult rolledBack = run(engine, "insert into t values (1)", false);
        assertThat(rolledBack.updateCount()).isEqualTo(1);
        assertThat(rolledBack.outcome()).isEqualTo(Outcome.ROLLED_BACK);
        assertThat(count(engine, "select count(*) from t")).isZero();

        RunResult committed = run(engine, "insert into t values (1)", true);
        assertThat(committed.updateCount()).isEqualTo(1);
        assertThat(committed.outcome()).isEqualTo(Outcome.COMMITTED);
        assertThat(count(engine, "select count(*) from t")).isEqualTo(1);
    }

    /** MariaDB answers a rollback that left something the same way, through MySQL's driver. */
    @ParameterizedTest
    @EnumSource
    void aChangeToATableWithoutTransactionsIsNotRolledBack(NonTransactional server) throws SQLException {
        try (HikariDataSource pool = newPool(server.container())) {
            server.createTables();

            RunResult deleted = runner.run("a", "db", pool, "delete from m", false);
            RunResult inserted = runner.run("a", "db", pool, "insert into i values (1)", false);
            RunResult read = runner.run("a", "db", pool, "select * from m", false);

            assertThat(deleted.updateCount()).isEqualTo(1);
            assertThat(deleted.outcome()).isEqualTo(Outcome.NOT_ROLLED_BACK);
            assertThat(count(server.container(), "select count(*) from m")).isZero();
            assertThat(inserted.outcome()).isEqualTo(Outcome.ROLLED_BACK);
            assertThat(count(server.container(), "select count(*) from i")).isZero();
            assertThat(read.outcome()).isEqualTo(Outcome.READ);
            assertThat(runner.run("a", "db", pool, "insert into m values (1)", true)
                            .outcome())
                    .isEqualTo(Outcome.COMMITTED);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
        }
    }

    /** MariaDB keeps the warnings of the application's own rollback until a statement touches a table. */
    @ParameterizedTest
    @EnumSource
    void aWarningTheApplicationLeftBehindIsNotTheStatements(NonTransactional server) throws SQLException {
        try (HikariDataSource pool = newPool(server.container())) {
            server.createTables();
            Map<String, Outcome> outcomes = new LinkedHashMap<>();
            outcomes.put("select 1", Outcome.READ);
            outcomes.put("select now()", Outcome.READ);
            outcomes.put("select * from i", Outcome.READ);
            outcomes.put("show tables", Outcome.READ);
            outcomes.put("insert into i values (1)", Outcome.ROLLED_BACK);
            outcomes.put("insert into m values (2)", Outcome.NOT_ROLLED_BACK);
            for (Map.Entry<String, Outcome> expected : outcomes.entrySet()) {
                leaveAWarningBehind(pool);

                assertThat(runner.run("a", "db", pool, expected.getKey(), false).outcome())
                        .as(expected.getKey())
                        .isEqualTo(expected.getValue());
            }
            leaveAWarningBehind(pool);
            assertThatThrownBy(() -> runner.run("a", "db", pool, "select nothing", false))
                    .isInstanceOf(SQLException.class);
        }
    }

    /** As an application does that rolls back a transaction with a change to {@code m} in it. */
    private static void leaveAWarningBehind(DataSource pool) throws SQLException {
        try (Connection connection = pool.getConnection();
                Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("delete from m where id = 9");
            statement.execute("insert into m values (9)");
            connection.rollback();
        }
    }

    /** The first row is in the table when the second one fails, with a commit as without. */
    @ParameterizedTest
    @EnumSource
    void aFailedChangeToATableWithoutTransactionsSaysWhatStayed(NonTransactional server) throws SQLException {
        try (HikariDataSource pool = newPool(server.container())) {
            for (boolean commit : List.of(false, true)) {
                server.createTables();

                assertThatThrownBy(() -> runner.run("a", "db", pool, "insert into m values (2), (2)", commit))
                        .isInstanceOf(ChangeStayedException.class)
                        .hasMessageContaining("does not take part in transactions")
                        .cause()
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("Duplicate entry");

                assertThat(count(server.container(), "select count(*) from m where id = 2"))
                        .isOne();
                assertThatThrownBy(() -> runner.run("a", "db", pool, "insert into i values (2), (2)", commit))
                        .isInstanceOf(SQLException.class);
                assertThat(count(server.container(), "select count(*) from i")).isZero();
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"MYSQL, true", "MYSQL, false", "MARIADB, true", "MARIADB, false"})
    void aStoppedChangeToATableWithoutTransactionsSaysWhatStayed(NonTransactional server, boolean cancelled)
            throws SQLException {
        try (HikariDataSource pool = newPool(server.container())) {
            server.createTables();
            String sql = "insert into m select if(x = 1, 10, 11 + sleep(20)) from"
                    + " (select 1 as x union all select 2) as two_rows";
            StatementRunner stopped = cancelled ? runner : runner(Duration.ofSeconds(2));

            CompletableFuture<Throwable> failure =
                    CompletableFuture.supplyAsync(() -> catchThrowable(() -> stopped.run("a", "db", pool, sql, false)));
            // the table itself is locked until the statement ends
            await().until(() -> count(
                            server.container(),
                            "select count(*) from information_schema.processlist"
                                    + " where info like 'insert into m%' and state = 'User sleep'")
                    == 1);
            if (cancelled) {
                assertThat(running.cancel("a")).isTrue();
            }

            assertThat(failure)
                    .succeedsWithin(ENDS_WITHIN)
                    .isInstanceOf(ChangeStayedException.class)
                    .extracting(Throwable::getCause)
                    .isInstanceOf(cancelled ? StatementCancelledException.class : StatementTimedOutException.class);
            assertThat(count(server.container(), "select count(*) from m where id = 10"))
                    .isOne();
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
        }
    }

    /** Its driver reports 0 changed rows for each, or the rows that a new table took. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "create table u (id int)",
                "create table u as select 1 as id",
                "comment on table t is 'a note'",
                "truncate table t"
            })
    void postgreSqlUndoesDdlWhichCountsNoRows(String sql) throws SQLException {
        RunResult result = run(Engine.POSTGRESQL, sql, false);

        assertThat(result.outcome()).isEqualTo(Outcome.ROLLED_BACK);
        assertThat(result.updateCount()).isEqualTo(-1);
        assertThat(tablesNamedU(Engine.POSTGRESQL)).isZero();
    }

    @Test
    void mySqlRefusesToCreateATableWithoutACommit() throws SQLException {
        assertThatThrownBy(() -> run(Engine.MYSQL, "create table u (id int)", false))
                .isInstanceOf(StatementRefusedException.class);

        assertThat(tablesNamedU(Engine.MYSQL)).isZero();
        assertThat(run(Engine.MYSQL, "create table u (id int)", true).outcome()).isEqualTo(Outcome.COMMITTED);
        assertThat(tablesNamedU(Engine.MYSQL)).isEqualTo(1);
    }

    /** With the pool's only slot taken, a refusal that borrowed would be the pool's own. */
    @ParameterizedTest
    @CsvSource({
        "POSTGRESQL, select 1; select 2",
        "MYSQL, select 1; select 2",
        "MYSQL, create table u (id int)",
    })
    void aRefusedStatementAsksForNoConnection(Engine engine, String sql) throws SQLException {
        try (Connection _ = pool(engine).getConnection()) {
            assertThatThrownBy(() -> run(engine, sql, false)).isInstanceOf(StatementRefusedException.class);
        }
        assertNoSlotIsLost(engine);
    }

    /** PostgreSQL alone would run both. */
    @ParameterizedTest
    @EnumSource
    void aSecondStatementIsRefused(Engine engine) {
        assertThatThrownBy(() -> run(engine, "select 1; select 2", false))
                .isInstanceOf(StatementRefusedException.class);
    }

    @ParameterizedTest
    @EnumSource
    void aStatementPastTheTimeoutTimesOut(Engine engine) throws SQLException {
        StatementRunner impatient = runner(Duration.ofSeconds(1));

        assertThatThrownBy(() -> impatient.run("a", engine.name(), pool(engine), engine.sleep, false))
                .isInstanceOf(StatementTimedOutException.class);

        assertNoSlotIsLost(engine);
    }

    @ParameterizedTest
    @EnumSource
    void aStatementCancelledFromAnotherThreadIsCancelled(Engine engine) throws SQLException {
        CompletableFuture<Throwable> failure = failureOf(runner, engine, engine.sleep);
        await().until(() -> count(engine, engine.countSleeping) == 1);

        assertThat(running.cancel("a")).isTrue();

        assertThat(failure).succeedsWithin(Duration.ofSeconds(4)).isInstanceOf(StatementCancelledException.class);
        assertNoSlotIsLost(engine);
    }

    /** The drivers ignore a cancel, and their own timeout, while they fetch more rows. */
    @ParameterizedTest
    @EnumSource
    void aResultThatStallsCanBeCancelled(Engine engine) throws SQLException {
        try (LogCapture studioLog = LogCapture.attach(StudioConnection.class);
                LogCapture hikariLog = LogCapture.attach("com.zaxxer.hikari", null)) {
            CompletableFuture<Throwable> failure = failureOf(runner, engine, engine.stallAfterFirstRows);
            await().until(() -> count(engine, engine.countStalled) == 1);

            assertThat(running.cancel("a")).isTrue();

            assertThat(failure).succeedsWithin(ENDS_WITHIN).isInstanceOf(StatementCancelledException.class);
            assertNoneActive(engine);
            assertThat(warnings(studioLog)).anyMatch(message -> message.startsWith("SQL Studio could not roll back"));
            assertThat(warnings(hikariLog)).allMatch(message -> message.contains("marked as broken"));
        }
        assertNoSlotIsLost(engine);
    }

    @ParameterizedTest
    @EnumSource
    void aResultThatStallsTimesOut(Engine engine) throws SQLException {
        StatementRunner impatient = runner(Duration.ofSeconds(1));

        try (LogCapture studioLog = LogCapture.attach(StudioConnection.class);
                LogCapture hikariLog = LogCapture.attach("com.zaxxer.hikari", null)) {
            assertThat(failureOf(impatient, engine, engine.stallAfterFirstRows))
                    .succeedsWithin(ENDS_WITHIN)
                    .isInstanceOf(StatementTimedOutException.class);
            assertNoneActive(engine);
            assertThat(warnings(studioLog)).anyMatch(message -> message.startsWith("SQL Studio could not roll back"));
            assertThat(warnings(hikariLog)).allMatch(message -> message.contains("marked as broken"));
        }
        assertNoSlotIsLost(engine);
    }

    /** The driver cancels on a connection of its own, which a full server refuses. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aStatementEndsThoughMySqlRefusesTheCancel(boolean cancelled) throws SQLException {
        // long enough for a slow host to fill the server first
        Duration timeout = Duration.ofSeconds(6);
        try (LogCapture runningLog = LogCapture.attach(RunningStatements.class);
                LogCapture studioLog = LogCapture.attach(StudioConnection.class);
                LogCapture hikariLog = LogCapture.attach("com.zaxxer.hikari", null);
                Connection admin = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
                Statement asAdmin = admin.createStatement()) {
            CompletableFuture<Throwable> failure =
                    failureOf(cancelled ? runner : runner(timeout), Engine.MYSQL, "select sleep(25)");
            await().until(() -> count(Engine.MYSQL, Engine.MYSQL.countSleeping) == 1);
            asAdmin.execute("set global max_connections = 1");
            try {
                if (cancelled) {
                    assertThat(running.cancel("a")).isTrue();
                }

                assertThat(failure)
                        .succeedsWithin(cancelled ? ENDS_WITHIN : timeout.plus(ENDS_WITHIN))
                        .isInstanceOf(cancelled ? StatementCancelledException.class : StatementTimedOutException.class);
                assertNoneActive(Engine.MYSQL);
            } finally {
                asAdmin.execute("set global max_connections = 151");
            }
            assertThat(warnings(runningLog))
                    .singleElement()
                    .asString()
                    .contains("could not cancel a statement", "SQLSTATE 08004")
                    .doesNotContain("Too many connections");
            assertThat(warnings(studioLog)).anyMatch(message -> message.startsWith("SQL Studio could not roll back"));
            assertThat(warnings(hikariLog)).allMatch(message -> message.contains("marked as broken"));
        }
        assertNoSlotIsLost(Engine.MYSQL);
    }

    /** The driver refuses an answer past the limit it is given, and counts each fetch on its own. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "select repeat('x', 10000) from generate_series(1, 1001)",
                "update t set id = id returning repeat('x', 10000)"
            })
    void postgreSqlsAnswerNeverSitsInTheHeapWhole(String sql) throws SQLException {
        execute(Engine.POSTGRESQL, "insert into t select x from generate_series(1, 1001) x");
        HikariDataSource limited = pool(Engine.POSTGRESQL);
        limited.addDataSourceProperty("maxResultBuffer", "2M");

        RunResult result = runner.run("a", "db", limited, sql, false);

        assertThat(result.rows()).hasSize(525);
        assertThat(result.cutBySize()).isTrue();
    }

    /** With the whole answer in the heap the server would be done; it is still sending while nobody reads. */
    @Test
    void mySqlsAnswerNeverSitsInTheHeapWhole() throws SQLException {
        List<Integer> sending = new ArrayList<>();
        DataSource watching = ProxyDataSourceBuilder.create(pool(Engine.MYSQL))
                .afterQuery((execution, queries) -> sending.add(countUnchecked(
                        Engine.MYSQL,
                        "select count(*) from information_schema.processlist where info like 'with recursive%'")))
                .buildProxy();

        RunResult result = runner.run(
                "a",
                "db",
                watching,
                "with recursive r (x) as (select 1 union all select x + 1 from r where x < 1000)"
                        + " select repeat('x', 20000) from r",
                false);

        assertThat(sending).containsExactly(1);
        assertThat(result.rows()).hasSize(525);
        assertThat(result.cutBySize()).isTrue();
        assertNoSlotIsLost(Engine.MYSQL);
    }

    @Test
    void aChangeThatReturnsRowsIsCommittedWhole() throws SQLException {
        execute(Engine.POSTGRESQL, "insert into t select 0 from generate_series(1, 2000)");

        RunResult result = run(Engine.POSTGRESQL, "update t set id = 1 returning id", true);

        assertThat(result.rows()).hasSize(1_000);
        assertThat(result.moreRows()).isTrue();
        assertThat(count(Engine.POSTGRESQL, "select count(*) from t where id = 1"))
                .isEqualTo(2_000);
    }

    /** PostgreSQL runs a function as its rows are read, so a query that ends early changes less. */
    @Test
    void aQueryThatChangesRowsIsCommittedWhole() throws SQLException {
        execute(
                Engine.POSTGRESQL,
                "create or replace function writes_a_row(x int) returns int language plpgsql"
                        + " as $$ begin insert into t values (x); return x; end $$");
        String sql = "select writes_a_row(x) from generate_series(1, 5000) x";

        RunResult result = run(Engine.POSTGRESQL, sql, true);

        assertThat(result.outcome()).isEqualTo(Outcome.COMMITTED);
        assertThat(result.rows()).hasSize(1_000);
        assertThat(result.moreRows()).isTrue();
        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isEqualTo(5_000);
        assertThat(run(Engine.POSTGRESQL, sql, false).rows()).hasSize(1_000);
        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isEqualTo(5_000);
    }

    /** MySQL's driver refuses the commit while a row of any of them is unread. */
    @ParameterizedTest
    @CsvSource({"2, 4, false", "50, 1000, true"})
    void aProcedureWithSeveralResultsIsCommitted(int rows, int shown, boolean moreRows) throws SQLException {
        execute(Engine.MYSQL, "drop procedure if exists several");
        execute(
                Engine.MYSQL,
                "create procedure several() begin insert into t values (0); select x.id from t x, t y;"
                        + " select 'second' union all select 'more'; select 'third'; insert into t values (0); end");
        execute(Engine.MYSQL, "insert into t values (0)" + ", (0)".repeat(rows - 2));

        RunResult result = run(Engine.MYSQL, "call several()", true);

        assertThat(result.rows()).hasSize(shown).containsOnly(List.of(text("0")));
        assertThat(result.moreRows()).isEqualTo(moreRows);
        assertThat(result.outcome()).isEqualTo(Outcome.COMMITTED);
        assertThat(count(Engine.MYSQL, "select count(*) from t")).isEqualTo(rows + 1);
        assertNoSlotIsLost(Engine.MYSQL);
    }

    @ParameterizedTest
    @EnumSource
    void aQueryCanBeCommitted(Engine engine) throws SQLException {
        assertThat(run(engine, "select 1", true).outcome()).isEqualTo(Outcome.COMMITTED);
    }

    /** MySQL has committed the table when the cancel arrives, PostgreSQL rolls it back. */
    @ParameterizedTest
    @CsvSource({"MYSQL, 1, true", "POSTGRESQL, 0, false"})
    void aCancelledCreateTableSaysWhetherItMayHaveTakenEffect(Engine engine, int tables, boolean mayHaveTakenEffect)
            throws SQLException {
        DataSource cancelling = ProxyDataSourceBuilder.create(pool(engine))
                .afterQuery((execution, queries) -> running.cancel("a"))
                .buildProxy();

        assertThatThrownBy(() -> runner.run("a", engine.name(), cancelling, "create table u (id int)", true))
                .isInstanceOfSatisfying(
                        StatementCancelledException.class,
                        cancelled -> assertThat(cancelled.getMessage().contains("may have taken effect"))
                                .isEqualTo(mayHaveTakenEffect));

        assertThat(tablesNamedU(engine)).isEqualTo(tables);
    }

    @Test
    void aTimedOutProcedureThatCommittedSaysSo() throws SQLException {
        execute(Engine.MYSQL, "drop procedure if exists commits");
        execute(Engine.MYSQL, "create procedure commits() begin insert into t values (1); commit; do sleep(5); end");

        assertThatThrownBy(
                        () -> runner(Duration.ofSeconds(1)).run("a", "db", pool(Engine.MYSQL), "call commits()", true))
                .isInstanceOf(StatementTimedOutException.class)
                .hasMessageContaining("may have taken effect");

        assertThat(count(Engine.MYSQL, "select count(*) from t")).isEqualTo(1);
    }

    @Test
    void aConstraintThatFailsTheCommitKeepsItsMessage() throws SQLException {
        execute(Engine.POSTGRESQL, "create table u (id int unique deferrable initially deferred)");

        assertThatThrownBy(() -> run(Engine.POSTGRESQL, "insert into u values (1), (1)", true))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("duplicate key value violates unique constraint");

        assertThat(count(Engine.POSTGRESQL, "select count(*) from u")).isZero();
    }

    /**
     * The connection dies after the statement ran, so the rollback, or the commit before it, finds it gone. On MySQL
     * nobody can ask any more whether the table takes part in transactions.
     */
    @ParameterizedTest(name = "{0}, commit {1}")
    @CsvSource({"POSTGRESQL, false", "POSTGRESQL, true", "MYSQL, false", "MYSQL, true"})
    void aConnectionKilledAfterTheStatementCommitsNothing(Engine engine, boolean commit) throws SQLException {
        DataSource killing = ProxyDataSourceBuilder.create(pool(engine))
                .afterQuery((execution, queries) -> killOthers(engine))
                .buildProxy();

        try (LogCapture studioLog = LogCapture.attach(StudioConnection.class);
                LogCapture hikariLog = LogCapture.attach("com.zaxxer.hikari", null)) {
            Class<?> expected = commit
                    ? OutcomeUnknownException.class
                    : engine == Engine.MYSQL ? ChangeStayedException.class : SQLException.class;
            assertThatThrownBy(() -> runner.run("a", engine.name(), killing, "insert into t values (1)", commit))
                    .isInstanceOf(expected);

            assertThat(warnings(studioLog))
                    .satisfiesExactly(
                            message -> assertThat(message).startsWith("SQL Studio could not roll back"),
                            message -> assertThat(message).startsWith("SQL Studio could not restore read-only"));
            assertThat(warnings(hikariLog)).singleElement().asString().contains("marked as broken");
        }

        assertThat(count(engine, "select count(*) from t")).isZero();
        assertNoSlotIsLost(engine);
    }

    @Test
    void postgreSqlNamesItsTypes() throws SQLException {
        RunResult result = run(
                Engine.POSTGRESQL,
                "select 7::int4 as i, '{\"a\": 1}'::jsonb as j, array[1, 2]::int4[] as a, '\\x000102'::bytea as b",
                false);

        assertThat(result.columns())
                .containsExactly(
                        new Column("i", "int4"),
                        new Column("j", "jsonb"),
                        new Column("a", "_int4"),
                        new Column("b", "bytea"));
        assertThat(result.rows())
                .containsExactly(List.of(text("7"), text("{\"a\": 1}"), text("{1,2}"), new Cell(null, false, 3L)));
    }

    /** A prepared statement would take the operator for a placeholder. */
    @Test
    void postgreSqlsQuestionMarkOperatorRuns() throws SQLException {
        assertThat(run(Engine.POSTGRESQL, "select '{\"a\": 1}'::jsonb ? 'a'", false)
                        .rows())
                .containsExactly(List.of(text("t")));
    }

    @Test
    void mySqlNamesItsTypes() throws SQLException {
        execute(Engine.MYSQL, "create table u (j json, n tinyint(1), b varbinary(8), l blob, m bit(8))");
        execute(Engine.MYSQL, "insert into u values ('{\"a\": 1}', 7, x'000102', x'0001', b'101')");

        RunResult result = run(Engine.MYSQL, "select * from u", false);

        assertThat(result.columns())
                .containsExactly(
                        new Column("j", "JSON"),
                        new Column("n", "BIT"),
                        new Column("b", "VARBINARY"),
                        new Column("l", "BLOB"),
                        new Column("m", "BIT"));
        assertThat(result.rows())
                .containsExactly(List.of(
                        text("{\"a\": 1}"),
                        text("7"),
                        new Cell(null, false, 3L),
                        new Cell(null, false, 2L),
                        text("5")));
    }

    /** Why statement-from-trace.js fills a time bound in another zone on these. CalendarBoundTimesIT shows PostgreSQL. */
    @ParameterizedTest
    @CsvSource({
        "MYSQL, Pacific/Kiritimati",
        "MYSQL, America/New_York",
        "MARIADB, Pacific/Kiritimati",
        "H2, Pacific/Kiritimati"
    })
    void aTimeBoundInAnotherZoneIsFoundByTheClockOfThatZone(String database, String zone) throws SQLException {
        Timestamp moment = Timestamp.from(Instant.parse("2026-09-29T09:00:00Z"));
        Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone(zone));
        LocalDateTime clock = LocalDateTime.ofInstant(moment.toInstant(), ZoneId.of(zone));
        try (Connection connection =
                        switch (database) {
                            case "H2" -> DriverManager.getConnection("jdbc:h2:mem:");
                            case "MARIADB" -> connect(MARIADB);
                            default -> connect(MYSQL);
                        };
                Statement statement = connection.createStatement()) {
            statement.execute(
                    "H2".equals(database)
                            ? "create table moments (plain timestamp, zoned timestamp with time zone)"
                            : "create temporary table moments (plain datetime, zoned timestamp null)");
            try (PreparedStatement insert = connection.prepareStatement("insert into moments values (?, ?)")) {
                insert.setTimestamp(1, moment, calendar);
                insert.setTimestamp(2, moment, calendar);
                insert.executeUpdate();
            }
            for (String column : List.of("plain", "zoned")) {
                try (ResultSet found =
                        statement.executeQuery("select count(*) from moments where " + column + " = '" + clock + "'")) {
                    ResultSets.assertHasRow(found);
                    assertThat(found.getInt(1)).as(column).isOne();
                }
            }
        }
    }

    @Test
    void theServersNoticesAreShown() throws SQLException {
        assertThat(run(Engine.POSTGRESQL, "create table if not exists t (id int)", false)
                        .warnings())
                .containsExactly("relation \"t\" already exists, skipping");
        assertThat(run(Engine.MYSQL, "insert ignore into t values ('x')", false).warnings())
                .singleElement()
                .asString()
                .contains("Incorrect integer value");
        assertThat(run(Engine.MYSQL, "select cast('x' as signed)", false).warnings())
                .singleElement()
                .asString()
                .contains("Truncated incorrect INTEGER value");
    }

    /** MySQL's driver must not be asked for them while rows are unread, so it has none to show. */
    @Test
    void aResultWithMoreRowsKeepsItsNotices() throws SQLException {
        execute(
                Engine.POSTGRESQL,
                "create or replace function noisy() returns int language plpgsql"
                        + " as $$ begin raise notice 'hello'; return 1; end $$");

        RunResult onPostgreSql =
                run(Engine.POSTGRESQL, "select x, (select noisy()) from generate_series(1, 1500) x", false);
        RunResult onMySql = run(
                Engine.MYSQL,
                "with recursive r (x) as (select 1 union all select x + 1 from r where x < 1000)"
                        + " select x, cast('x' as signed) from r union all select 1, 1",
                false);

        assertThat(onPostgreSql.moreRows()).isTrue();
        assertThat(onPostgreSql.warnings()).containsExactly("hello");
        assertThat(onMySql.moreRows()).isTrue();
        assertThat(onMySql.warnings()).isEmpty();
        assertNoSlotIsLost(Engine.MYSQL);
    }

    @ParameterizedTest
    @EnumSource
    void allRowsAreCounted(Engine engine) throws SQLException {
        String rows = "with recursive r (x) as (select 1 union all select x + 1 from r where x < 900)"
                + " select x from r -- all of them";

        assertThat(runner.count("a", engine.name(), pool(engine), rows)).isEqualTo(900);
        assertThat(run(engine, rows, false).rows()).hasSize(900);
    }

    /** A WITH statement counts as a query, and the row limit of one must not reach what it inserts. */
    @Test
    void anInsertBehindAWithIsWhole() throws SQLException {
        RunResult result = run(
                Engine.POSTGRESQL,
                "with r as (select x from generate_series(1, 1500) x) insert into t select x from r",
                true);

        assertThat(result.updateCount()).isEqualTo(1_500);
        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isEqualTo(1_500);
    }

    /** Its answer is the SELECT's, which counts no changed rows. */
    @Test
    void aChangeInsideAWithIsNoRead() throws SQLException {
        String sql = "with x as (insert into t values (7) returning id) select * from x";

        RunResult rolledBack = run(Engine.POSTGRESQL, sql, false);
        assertThat(rolledBack.rows()).containsExactly(List.of(text("7")));
        assertThat(rolledBack.updateCount()).isNull();
        assertThat(rolledBack.outcome()).isEqualTo(Outcome.ROLLED_BACK);
        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isZero();

        assertThat(run(Engine.POSTGRESQL, sql, true).outcome()).isEqualTo(Outcome.COMMITTED);
        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isEqualTo(1);
        assertThat(run(Engine.POSTGRESQL, "with x as (select * from t for update) select * from x", false)
                        .outcome())
                .isEqualTo(Outcome.READ);
    }

    @ParameterizedTest
    @ValueSource(strings = {"delete from t", "insert into t values (2)", "update t set id = 2"})
    void explainingAChangeLeavesTheRows(String sql) throws SQLException {
        execute(Engine.POSTGRESQL, "insert into t values (1)");

        StatementPlan plan = explain(sql, false);

        assertThat(plan.root()).isNotNull();
        assertThat(count(Engine.POSTGRESQL, "select count(*) from t where id = 1"))
                .isEqualTo(1);
        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isEqualTo(1);
        assertNoSlotIsLost(Engine.POSTGRESQL);
    }

    /** The first two would run behind the word EXPLAIN. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "analyze delete from t",
                "(analyze) insert into t values (2)",
                "select 1; insert into t values (2)",
                "explain select 1; insert into t values (2)"
            })
    void whatWouldRunBehindAnExplainIsRefused(String sql) throws SQLException {
        execute(Engine.POSTGRESQL, "insert into t values (1)");

        assertThatThrownBy(() -> explain(sql, false)).isInstanceOf(StatementRefusedException.class);

        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isEqualTo(1);
    }

    /** PostgreSQL calls it while it plans, and lets an immutable function write only through another one. */
    @Test
    void aFunctionThatWritesWhilePlanningIsStopped() throws SQLException {
        execute(
                Engine.POSTGRESQL,
                "create or replace function writes() returns int language plpgsql"
                        + " as $$ begin insert into t values (1); return 1; end $$");
        execute(
                Engine.POSTGRESQL,
                "create or replace function claims_to_be_immutable() returns int language plpgsql immutable"
                        + " as $$ begin return writes(); end $$");

        assertThatThrownBy(() -> explain("select claims_to_be_immutable()", false))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("read-only transaction");

        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isZero();
        assertNoSlotIsLost(Engine.POSTGRESQL);
    }

    @Test
    void anExplainThatPlansTooLongTimesOut() throws SQLException {
        execute(
                Engine.POSTGRESQL,
                "create or replace function sleeps() returns int language plpgsql immutable"
                        + " as $$ begin perform pg_sleep(5); return 1; end $$");

        assertThatThrownBy(() -> explainer(Duration.ofSeconds(1))
                        .explain("a", "db", pool(Engine.POSTGRESQL), "select sleeps()", false))
                .isInstanceOf(StatementTimedOutException.class);

        assertNoSlotIsLost(Engine.POSTGRESQL);
    }

    @Test
    void anInsertInAWithIsNotRunForItsTimings() throws SQLException {
        assertThatThrownBy(() -> explain("with r as (insert into t values (1) returning id) select id from r", true))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("read-only transaction");

        assertThat(count(Engine.POSTGRESQL, "select count(*) from t")).isZero();
    }

    /** The plan holds the 1 row that is left, and the size comes from the statistics. */
    @Test
    void theSizeOfAScannedTableIsLookedUp() throws SQLException {
        execute(Engine.POSTGRESQL, "create table u (id int) with (autovacuum_enabled = off)");
        execute(Engine.POSTGRESQL, "insert into u select x from generate_series(1, 20000) x");
        assertThat(explain("select id from u where id = 5", false).findings()).isEmpty();
        execute(Engine.POSTGRESQL, "analyze u");

        assertThat(explain("select id from u where id = 5", false).findings())
                .extracting(Finding::type, Finding::text)
                .containsExactly(
                        tuple(
                                FindingType.DISCARDING_SCAN,
                                "Expected to read 20,000 rows of public.u and keep 1."
                                        + " An index usually helps where the condition compares a column itself with a value."));
        assertThat(explain("select id from u where id = 5", true).findings())
                .extracting(Finding::type)
                // whether a step takes 10 ms is up to the host
                .filteredOn(type -> type != FindingType.SLOWEST_STEP)
                .containsExactly(FindingType.DISCARDING_SCAN);
    }

    /** Only the size of the table tells that all passes together read little. */
    @Test
    void aSmallTableMayBeScannedForEachRow() throws SQLException {
        execute(Engine.POSTGRESQL, "create table u (id int) with (autovacuum_enabled = off)");
        execute(Engine.POSTGRESQL, "insert into u values (1), (2), (3)");
        execute(Engine.POSTGRESQL, "insert into t select x from generate_series(1, 2000) x");
        execute(Engine.POSTGRESQL, "analyze t");
        String sql = "select id, (select u.id from u where u.id = t.id) from t";
        assertThat(explain(sql, false).findings()).extracting(Finding::type).containsExactly(FindingType.REPEATED_SCAN);

        execute(Engine.POSTGRESQL, "analyze u");

        assertThat(explain(sql, false).findings()).isEmpty();
    }

    /** On twice the pages it had when it was analyzed. */
    @Test
    void aTableThatHasGrownIsReckonedAsThePlannerDoes() throws SQLException {
        execute(Engine.POSTGRESQL, "create table u (id int) with (autovacuum_enabled = off)");
        execute(Engine.POSTGRESQL, "insert into u select x from generate_series(1, 20000) x");
        execute(Engine.POSTGRESQL, "analyze u");
        execute(Engine.POSTGRESQL, "insert into u select x from generate_series(20001, 40000) x");

        assertThat(explain("select id from u where id = 5", false).findings())
                .singleElement()
                .extracting(Finding::text)
                .asString()
                .matches("Expected to read (39|40),\\d{3} rows of public\\.u and keep \\d\\. .*");
    }

    /** A read-only transaction lets it through, and only the rollback takes the table away. */
    @Test
    void aSelectIntoLeavesNoTableBehindItsTimings() throws SQLException {
        execute(Engine.POSTGRESQL, "insert into t values (1)");

        assertThat(explain("select * into u from t", true).root()).isNotNull();

        assertThat(tablesNamedU(Engine.POSTGRESQL)).isZero();
        assertNoSlotIsLost(Engine.POSTGRESQL);
    }

    /** With a timeout for one, which must not hide the plan that is there already. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPlanIsShownThoughItsTablesSizesAreNot(boolean timedOut) throws SQLException {
        PlanCall failingLookup = new PlanCall() {
            @Override
            public <T> T run(Statement statement, SqlCall<T> call) throws SQLException {
                if (statement instanceof PreparedStatement) {
                    if (timedOut) {
                        throw new StatementTimedOutException(1, false, null);
                    }
                    throw new SQLException("permission denied for table pg_class");
                }
                return call.call();
            }
        };

        try (Connection connection = Engine.POSTGRESQL.connect()) {
            StatementPlan plan = new PostgresPlanReader()
                    .explain(
                            connection,
                            new CheckedStatement("select id from t where id = 5", "SELECT", StatementKind.QUERY, false),
                            false,
                            failingLookup);

            assertThat(plan.root()).isNotNull();
            assertThat(plan.findings()).isEmpty();
        }
    }

    @Test
    void aPlaceholderFailsWithTheDatabasesOwnError() {
        assertThatThrownBy(() -> explain("select id from t where id = ?", false))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("syntax error");
    }

    @ParameterizedTest
    @EnumSource
    void aMySqlPlanIsReadWithTimingsAndWithout(MySqlVersion version) throws SQLException {
        try (HikariDataSource pool = newPool(version.container())) {
            createNumbers(version.container());

            StatementPlan estimated = explain(pool, "select id from numbers where value = 5", false);
            StatementPlan measured = explain(pool, "select id from numbers where value = 5", true);

            assertThat(estimated.root()).isNotNull();
            assertThat(estimated.root().timeMs()).isNull();
            assertThat(estimated.findings()).extracting(Finding::type).containsExactly(FindingType.LARGE_SCAN);
            assertThat(measured.root()).isNotNull();
            assertThat(measured.root().timeMs()).isPositive();
            assertThat(measured.findings())
                    .extracting(Finding::type)
                    // whether a step takes 10 ms is up to the host
                    .filteredOn(type -> type != FindingType.SLOWEST_STEP)
                    .containsExactly(FindingType.DISCARDING_SCAN);
            assertThat(measured.findings().getFirst().text())
                    .startsWith("Read 20,000 rows of test.numbers and kept 1.");
        }
    }

    /** The table was analyzed while it was empty, and the server has read it anew since. */
    @ParameterizedTest
    @EnumSource
    void statisticsOlderThanTheRowsAreFound(MySqlVersion version) throws SQLException {
        MySQLContainer server = version.container();
        createNumbers(server);
        execute(server, "drop table if exists loaded");
        execute(server, "create table loaded (id int primary key, value int) stats_auto_recalc = 0");
        execute(server, "analyze table loaded");
        execute(server, "insert into loaded select id, value from numbers");
        try (Connection admin = DriverManager.getConnection(server.getJdbcUrl(), "root", server.getPassword());
                Statement asAdmin = admin.createStatement();
                HikariDataSource pool = newPool(server)) {
            asAdmin.execute("flush tables test.loaded");

            assertThat(explain(pool, "select id from loaded where value > 0", true)
                            .findings())
                    .extracting(Finding::type)
                    .contains(FindingType.ESTIMATE_OFF);
            assertThat(explain(pool, "select id from numbers where value > 0", true)
                            .findings())
                    .extracting(Finding::type)
                    .doesNotContain(FindingType.ESTIMATE_OFF);
        }
    }

    /** MySQL 8.4 starts with version 1, which has no timings. */
    @ParameterizedTest
    @CsvSource({
        "select 1, false",
        "select 1, true",
        "select nothing, true",
        "select sleep(5), true",
    })
    void thePlanFormatIsRestoredForTheNextBorrower(String sql, boolean timings) throws SQLException {
        try (HikariDataSource hikari = newPool(MYSQL_84);
                Connection only = connect(MYSQL_84)) {
            for (DataSource dataSource : List.of(hikari, new SingleConnectionDataSource(only, true))) {
                Throwable failure = catchThrowable(
                        () -> explainer(Duration.ofSeconds(1)).explain("a", "db", dataSource, sql, timings));

                assertThat(failure == null).isEqualTo("select 1".equals(sql));
                assertThat(planFormat(dataSource)).isEqualTo("1");
            }
        }
    }

    @Test
    void thePlanFormatIsRestoredAfterACancel() throws SQLException {
        try (Connection only = connect(MYSQL_84)) {
            DataSource dataSource = new SingleConnectionDataSource(only, true);
            CompletableFuture<Throwable> failure = CompletableFuture.supplyAsync(
                    () -> catchThrowable(() -> explain(dataSource, "select sleep(20)", true)));
            await().until(() -> count(
                            MYSQL_84,
                            "select count(*) from information_schema.processlist"
                                    + " where info like 'explain analyze%' and state = 'User sleep'")
                    == 1);

            assertThat(running.cancel("a")).isTrue();

            assertThat(failure).succeedsWithin(ENDS_WITHIN).isInstanceOf(StatementCancelledException.class);
            assertThat(planFormat(dataSource)).isEqualTo("1");
        }
    }

    /** Another pool than Hikari would lend it out again, with a setting the application did not make. */
    @Test
    void aConnectionThatKeepsThePlanFormatIsDropped() throws SQLException {
        try (Connection only = connect(MYSQL_84);
                LogCapture log = LogCapture.attach(MySqlPlanReader.class);
                LogCapture studioLog = LogCapture.attach(StudioConnection.class)) {
            DataSource failingToRestore = ProxyDataSourceBuilder.create(new SingleConnectionDataSource(only, true))
                    .beforeQuery((_, queries) -> {
                        if (queries.getFirst().getQuery().endsWith("explain_json_format_version = 1")) {
                            throw new IllegalStateException("not restored");
                        }
                    })
                    .buildProxy();

            Throwable failure = catchThrowable(() -> explain(failingToRestore, "select 1", false));

            assertThat(only.isClosed()).isTrue();
            assertThat(failure).isInstanceOf(SQLException.class);
            assertThat(warnings(log))
                    .containsExactly("SQL Studio could not restore explain_json_format_version and drops the"
                            + " connection: java.lang.IllegalStateException");
            assertThat(warnings(studioLog)).isNotEmpty();
        }
    }

    /** MySQL fills a derived table while it plans. */
    @ParameterizedTest
    @EnumSource
    void aFunctionThatWritesInADerivedTableLeavesNoRow(MySqlVersion version) throws SQLException {
        MySQLContainer server = version.container();
        try (Connection admin = DriverManager.getConnection(server.getJdbcUrl(), "root", server.getPassword());
                Statement asAdmin = admin.createStatement();
                HikariDataSource pool = newPool(server)) {
            asAdmin.execute("set global log_bin_trust_function_creators = 1");
            execute(server, "create table if not exists written (id int)");
            execute(server, "drop function if exists writes");
            execute(
                    server,
                    "create function writes() returns int modifies sql data"
                            + " begin insert into written values (1); return 1; end");

            for (boolean timings : List.of(false, true)) {
                assertThatThrownBy(() -> explain(pool, "select * from (select writes()) as d", timings))
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("READ ONLY transaction");
            }

            assertThat(count(server, "select count(*) from written")).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"delete from t", "insert into t values (2)", "update t set id = 2"})
    void mySqlDoesNotExplainAChange(String sql) {
        assertThatThrownBy(() -> explain(pool(Engine.MYSQL), sql, false))
                .isInstanceOf(StatementRefusedException.class)
                .hasMessage("MySQL does not explain a change to rows on a read-only connection."
                        + " Explain a SELECT with the same conditions instead.");
    }

    @Test
    void mariaDbsPlanIsShownAsText() throws SQLException {
        try (HikariDataSource pool = newPool(MARIADB)) {
            createNumbers(MARIADB);

            StatementPlan plan = explain(pool, "select id from numbers where value = 5", false);

            assertThat(plan.root()).isNull();
            assertThat(plan.findings()).isEmpty();
            assertThat(plan.raw().lines()).hasSize(2).first().asString().startsWith("id\tselect_type\ttable\ttype\t");
            assertThat(plan.raw().lines().skip(1)).singleElement().asString().contains("SIMPLE\tnumbers\tALL\t");
            assertThatThrownBy(() -> explain(pool, "select 1", true))
                    .isInstanceOf(StatementRefusedException.class)
                    .hasMessage("SQL Studio cannot read real timings from this database.");
        }
    }

    /** MariaDB does not know the setting either, and stands in for a MySQL before 8.3. */
    @Test
    void aServerWithoutThePlanFormatGivesText() throws SQLException {
        CheckedStatement statement = new CheckedStatement("select 1", "SELECT", StatementKind.QUERY, false);
        PlanCall call = new PlanCall() {
            @Override
            public <T> T run(Statement running, SqlCall<T> call) throws SQLException {
                return call.call();
            }
        };
        try (Connection connection = connect(MARIADB)) {
            StatementPlan plan = new MySqlPlanReader().explain(connection, statement, false, call);

            assertThat(plan.root()).isNull();
            assertThat(plan.raw()).startsWith("id\tselect_type\t");
            assertThatThrownBy(() -> new MySqlPlanReader().explain(connection, statement, true, call))
                    .isInstanceOf(StatementRefusedException.class)
                    .hasMessage("Real timings need MySQL 8.3 or later.");
        }
    }

    /** One of its 20,000 rows has the value 5. */
    private static void createNumbers(MySQLContainer server) throws SQLException {
        execute(server, "drop table if exists numbers");
        // the default 20 random pages put the 20,000 rows anywhere between 6,000 and 41,000
        execute(server, "create table numbers (id int primary key, value int) stats_sample_pages = 1000");
        execute(
                server,
                "insert into numbers with recursive one_to_ten (x) as"
                        + " (select 1 union all select x + 1 from one_to_ten where x < 10)"
                        + " select n, n from (select a.x + 10 * (b.x - 1) + 100 * (c.x - 1) + 1000 * (d.x - 1)"
                        + " + 10000 * (e.x - 1) as n from one_to_ten a, one_to_ten b, one_to_ten c, one_to_ten d,"
                        + " one_to_ten e where e.x <= 2) as numbered");
        execute(server, "analyze table numbers");
    }

    private static String planFormat(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("select @@session.explain_json_format_version")) {
            ResultSets.assertHasRow(result);
            return result.getString(1);
        }
    }

    private StatementPlan explain(String sql, boolean timings) throws SQLException {
        return explain(pool(Engine.POSTGRESQL), sql, timings);
    }

    private StatementPlan explain(DataSource dataSource, String sql, boolean timings) throws SQLException {
        return explainer(Duration.ofSeconds(30)).explain("a", "db", dataSource, sql, timings);
    }

    private StatementExplainer explainer(Duration timeout) {
        return new StatementExplainer(
                connections,
                running,
                new PlanReaders(List.of(new PostgresPlanReader(), new MySqlPlanReader(), new RawPlanReader())),
                timeout);
    }

    private CompletableFuture<Throwable> failureOf(StatementRunner runner, Engine engine, String sql) {
        DataSource pool = pool(engine);
        return CompletableFuture.supplyAsync(
                () -> catchThrowable(() -> runner.run("a", engine.name(), pool, sql, false)));
    }

    /** At once: a wait would hide a slot that comes back late. */
    private void assertNoneActive(Engine engine) {
        assertThat(pool(engine).getHikariPoolMXBean().getActiveConnections()).isZero();
    }

    private void assertNoSlotIsLost(Engine engine) throws SQLException {
        assertNoneActive(engine);
        assertThat(run(engine, "select 1", false).rows()).containsExactly(List.of(text("1")));
        assertThat(pool(engine).getHikariPoolMXBean().getActiveConnections()).isZero();
    }

    private RunResult run(Engine engine, String sql, boolean commit) throws SQLException {
        return runner.run("next", engine.name(), pool(engine), sql, commit);
    }

    private StatementRunner runner(Duration timeout) {
        return new StatementRunner(connections, running, timeout);
    }

    /** One slot, so a lost one fails the next run. */
    private HikariDataSource pool(Engine engine) {
        return pools.computeIfAbsent(engine, _ -> newPool(engine.container()));
    }

    private static HikariDataSource newPool(JdbcDatabaseContainer<?> container) {
        HikariDataSource pool = new SettledHikariDataSource();
        pool.setJdbcUrl(container.getJdbcUrl());
        pool.setUsername(container.getUsername());
        pool.setPassword(container.getPassword());
        pool.setMaximumPoolSize(1);
        return pool;
    }

    private static Connection connect(JdbcDatabaseContainer<?> container) throws SQLException {
        return DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(), container.getPassword());
    }

    private static List<String> warnings(LogCapture log) {
        return log.events().stream()
                .filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private static Cell text(String text) {
        return new Cell(text, false, null);
    }

    private static int tablesNamedU(Engine engine) throws SQLException {
        return count(engine, "select count(*) from information_schema.tables where table_name = 'u'");
    }

    /** Ends every connection but its own, and returns once the server has let go of them. */
    private static void killOthers(Engine engine) {
        try {
            List<String> answers = new ArrayList<>();
            query(engine.container(), engine.killOthers, answers::add);
            for (String answer : answers) {
                if (answer.startsWith("kill")) {
                    execute(engine, answer);
                }
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
        await().until(() -> count(engine, engine.countOthers) == 0);
    }

    private static int countUnchecked(Engine engine, String sql) {
        try {
            return count(engine, sql);
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    private static void execute(Engine engine, String sql) throws SQLException {
        execute(engine.container(), sql);
    }

    private static void execute(JdbcDatabaseContainer<?> container, String sql) throws SQLException {
        try (Connection connection = connect(container);
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int count(Engine engine, String sql) throws SQLException {
        return count(engine.container(), sql);
    }

    private static int count(JdbcDatabaseContainer<?> container, String sql) throws SQLException {
        List<String> answers = new ArrayList<>();
        query(container, sql, answers::add);
        return Integer.parseInt(answers.getFirst());
    }

    private static void query(JdbcDatabaseContainer<?> container, String sql, Consumer<String> row)
            throws SQLException {
        try (Connection connection = connect(container);
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                row.accept(result.getString(1));
            }
        }
    }
}
