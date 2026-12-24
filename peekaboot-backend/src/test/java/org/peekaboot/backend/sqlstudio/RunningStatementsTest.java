package org.peekaboot.backend.sqlstudio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import ch.qos.logback.classic.Level;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.SettledHikariDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class RunningStatementsTest {

    private static final String QUERY_CANCELED = "57014";

    private final RunningStatements running = new RunningStatements(Duration.ofMillis(100));

    private Connection connection;
    private Statement statement;

    @BeforeEach
    void connect() throws SQLException {
        connection = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID());
        statement = connection.createStatement();
    }

    @AfterEach
    void disconnect() throws SQLException {
        connection.close();
    }

    @Test
    void aCallGivesItsResultAndFreesTheDataSource() throws SQLException {
        assertThat(running.during("a", "db", statement, () -> 1)).isEqualTo(1);
        assertThat(running.during("b", "db", statement, () -> 2)).isEqualTo(2);
    }

    @Test
    void aDataSourceRunsOneStatementAtATime() throws SQLException {
        running.during("a", "db", statement, () -> {
            assertThatThrownBy(() -> running.during("b", "db", statement, () -> 1))
                    .isInstanceOf(StudioBusyException.class);
            assertThatThrownBy(() -> running.during("a", "db", statement, () -> 1))
                    .isInstanceOf(StudioBusyException.class);
            assertThatThrownBy(() -> running.claim("a", "db")).isInstanceOf(StudioBusyException.class);
            return running.during("b", "other", statement, () -> 1);
        });
    }

    @Test
    void aClaimKeepsTheDataSourceBetweenItsStatements() throws SQLException {
        try (RunningStatements.Claim claim = running.claim("a", "db")) {
            running.during("a", "db", statement, () -> 1);

            assertThatThrownBy(() -> running.during("b", "db", statement, () -> 1))
                    .isInstanceOf(StudioBusyException.class);
            assertThat(running.during("a", "db", statement, () -> 2)).isEqualTo(2);
            claim.finish();
        }

        assertThat(running.during("b", "db", statement, () -> 3)).isEqualTo(3);
    }

    @Test
    void aFailedCallFreesTheDataSource() throws SQLException {
        SQLException failure = new SQLException("syntax error");

        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    throw failure;
                }))
                .isSameAs(failure);

        assertThat(running.during("b", "db", statement, () -> 1)).isEqualTo(1);
    }

    @Test
    void anUncheckedExceptionOfADriverReadsLikeItsSqlException() {
        RuntimeException failure = new StringIndexOutOfBoundsException("begin 3, end 2");

        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    throw failure;
                }))
                .isInstanceOf(SQLException.class)
                .hasMessage("begin 3, end 2")
                .hasCause(failure);
        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    throw new IllegalStateException();
                }))
                .isInstanceOf(SQLException.class)
                .hasMessage("java.lang.IllegalStateException");
    }

    @Test
    void aCancelledStatementThatAnswersNormallyIsCancelled() throws SQLException {
        try (RunningStatements.Claim _ = running.claim("a", "db")) {
            assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                        assertThat(running.cancel("a")).isTrue();
                        return 1;
                    }))
                    .isInstanceOf(StatementCancelledException.class);
        }

        assertThat(running.during("a", "db", statement, () -> 2)).isEqualTo(2);
    }

    @Test
    void aCancelledStatementThatFailsIsCancelled() {
        SQLException failure = new SQLTimeoutException("cancelled", QUERY_CANCELED);

        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    running.cancel("a");
                    throw failure;
                }))
                .isInstanceOf(StatementCancelledException.class)
                .hasCause(failure);
    }

    @Test
    void aCancelReachesOnlyTheStatementItNames() throws SQLException {
        running.during("a", "db", statement, () -> {
            assertThat(running.cancel("b")).isFalse();
            assertThatThrownBy(() -> running.during("b", "other", statement, () -> {
                        assertThat(running.cancel("b")).isTrue();
                        return 1;
                    }))
                    .isInstanceOf(StatementCancelledException.class);
            return 1;
        });
    }

    @Test
    void aCancelBeforeTheStatementExistsKeepsItFromRunning() throws SQLException {
        try (RunningStatements.Claim _ = running.claim("a", "db")) {
            assertThat(running.cancel("a")).isTrue();

            assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                        throw new AssertionError("ran");
                    }))
                    .isInstanceOf(StatementCancelledException.class);
        }

        try (RunningStatements.Claim _ = running.claim("a", "db")) {
            assertThat(running.during("a", "db", statement, () -> 1)).isEqualTo(1);
        }
    }

    @Test
    void aCancelAfterTheStatementStillStopsTheCommit() throws SQLException {
        try (RunningStatements.Claim claim = running.claim("a", "db")) {
            running.during("a", "db", statement, () -> 1);
            assertThat(running.cancel("a")).isTrue();

            assertThatThrownBy(claim::finish).isInstanceOf(StatementCancelledException.class);
        }
    }

    @Test
    void aCancelThatComesTooLateIsRefused() throws SQLException {
        assertThat(running.cancel("a")).isFalse();
        try (RunningStatements.Claim claim = running.claim("a", "db")) {
            running.during("a", "db", statement, () -> 1);
            claim.finish();

            assertThat(running.cancel("a")).isFalse();
        }
        assertThat(running.cancel("a")).isFalse();
    }

    @Test
    void aShutdownCancelsEveryStatement() {
        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    assertThatThrownBy(() -> running.during("b", "other", statement, () -> {
                                running.shutDown();
                                return 1;
                            }))
                            .isInstanceOf(StatementCancelledException.class);
                    return 1;
                }))
                .isInstanceOf(StatementCancelledException.class)
                .hasMessage("The statement was cancelled because the application is shutting down.");
    }

    @Test
    void aStatementOfTheUsersOwnCancelKeepsItsReasonDuringAShutdown() {
        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    running.cancel("a");
                    running.shutDown();
                    return 1;
                }))
                .hasMessage("The statement was cancelled.");
    }

    @Test
    void aShutdownAcceptsNoMoreStatements() {
        running.shutDown();

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> running.claim("a", "db"))
                    .isInstanceOf(StatementRefusedException.class)
                    .hasMessage("The application is shutting down, so SQL Studio runs no more statements.");
        }
    }

    @Test
    void aShutdownLeavesACommitUnderWayAlone() throws SQLException {
        try (RunningStatements.Claim claim = running.claim("a", "db")) {
            running.during("a", "db", statement, () -> 1);
            claim.finish();
            running.shutDown();

            assertThatCode(claim::finish).doesNotThrowAnyException();
        }
    }

    @Test
    void aCancelTheDriverRefusesStillCountsAsOne() throws SQLException {
        Statement closed = connection.createStatement();

        try (LogCapture log = LogCapture.attach(RunningStatements.class)) {
            assertThatThrownBy(() -> running.during("a", "db", closed, () -> {
                        closed.close();
                        assertThat(running.cancel("a")).isTrue();
                        return 1;
                    }))
                    .isInstanceOf(StatementCancelledException.class);

            assertThat(log.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("The driver could not cancel a statement:"
                                + " org.h2.jdbc.JdbcSQLNonTransientException, SQLSTATE 90007");
            });
        }
    }

    @Test
    void aDriversCancelBeforeTheTimeoutIsItsOwnError() throws SQLException {
        SQLException failure = new SQLException("canceling statement due to statement timeout", QUERY_CANCELED);
        statement.setQueryTimeout(30);

        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    throw failure;
                }))
                .isSameAs(failure);
    }

    @Test
    void aFailureOfAnotherKindAfterTheTimeoutIsItsOwnError() throws SQLException {
        SQLException failure = new SQLException("connection reset", "08006");
        statement.setQueryTimeout(1);

        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    sleepPastASecond();
                    throw failure;
                }))
                .isSameAs(failure);
    }

    @Test
    void aStatementTheDriverStopsAtTheTimeoutTimedOut() throws SQLException {
        // PostgreSQL's driver marks its timeout with the SQLSTATE alone
        SQLException failure = new SQLException("canceling statement due to user request", QUERY_CANCELED);
        statement.setQueryTimeout(1);

        assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                    sleepPastASecond();
                    throw failure;
                }))
                .isInstanceOf(StatementTimedOutException.class)
                .hasMessage("The statement was stopped after 1 second.")
                .hasCause(failure);
    }

    /** A driver cancels and times out only while it executes, not while it fetches more rows. */
    @Test
    void aCancelTheDriverIgnoresEndsTheConnection() throws SQLException {
        CountDownLatch aborted = new CountDownLatch(1);

        assertThatThrownBy(() -> running.during("a", "db", abortable(aborted), () -> {
                    running.cancel("a");
                    awaitAbort(aborted);
                    throw new SQLException("socket closed", "08006");
                }))
                .isInstanceOf(StatementCancelledException.class);
    }

    @Test
    void aTimeoutTheDriverIgnoresEndsTheConnection() throws SQLException {
        CountDownLatch aborted = new CountDownLatch(1);
        Statement abortable = abortable(aborted);
        abortable.setQueryTimeout(1);

        assertThatThrownBy(() -> running.during("a", "db", abortable, () -> {
                    awaitAbort(aborted);
                    throw new SQLException("socket closed", "08006");
                }))
                .isInstanceOf(StatementTimedOutException.class);
        assertThatThrownBy(() -> running.during("a", "db", abortable, () -> {
                    sleep(1_300);
                    return 1;
                }))
                .isInstanceOf(StatementTimedOutException.class);
    }

    @Test
    void aStatementThatEndedInTimeKeepsItsConnection() throws Exception {
        CountDownLatch aborted = new CountDownLatch(1);
        Statement abortable = abortable(aborted);
        abortable.setQueryTimeout(1);

        running.during("a", "db", abortable, () -> 1);
        assertThatThrownBy(() -> running.during("a", "db", abortable, () -> {
                    running.cancel("a");
                    return 1;
                }))
                .isInstanceOf(StatementCancelledException.class);

        assertThat(aborted.await(1_300, TimeUnit.MILLISECONDS)).isFalse();
    }

    @Test
    void aStatementThatCommitsByItselfMayHaveTakenEffectOnceItRan() throws SQLException {
        statement.setQueryTimeout(1);
        try (RunningStatements.Claim claim = running.claim("a", "db")) {
            claim.mayCommitByItself();
            assertThatThrownBy(() -> running.during("a", "db", statement, () -> {
                        sleepPastASecond();
                        throw new SQLTimeoutException("cancelled", QUERY_CANCELED);
                    }))
                    .isInstanceOf(StatementTimedOutException.class)
                    .hasMessage("The statement was stopped after 1 second. It may have taken effect all the same,"
                            + " because the database can commit it by itself.");
        }

        try (RunningStatements.Claim claim = running.claim("a", "db")) {
            claim.mayCommitByItself();
            running.cancel("a");
            assertThatThrownBy(() -> running.during("a", "db", statement, () -> 1))
                    .hasMessage("The statement was cancelled.");
        }
    }

    /** On a server that hangs it takes a driver up to 30 seconds to give its cancel up. */
    @Test
    void aCancelThatHangsHoldsUpNeitherItsCallerNorTheAbort() throws Exception {
        CountDownLatch hanging = new CountDownLatch(1);
        StallingDataSource driver = new StallingDataSource(new SingleConnectionDataSource(connection, true), () -> {
            hanging.await(20, TimeUnit.SECONDS);
            return null;
        });
        Statement stalling = driver.getConnection().createStatement();
        CompletableFuture<Void> run = CompletableFuture.runAsync(() -> assertThatThrownBy(
                        () -> running.during("a", "db", stalling, () -> stalling.execute(StallingDataSource.STALLING)))
                .isInstanceOf(StatementCancelledException.class));
        assertThat(driver.stalled().await(10, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<Boolean> cancel = CompletableFuture.supplyAsync(() -> running.cancel("a"));

        assertThat(cancel).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(true);
        assertThat(run).succeedsWithin(Duration.ofSeconds(5));
        hanging.countDown();
    }

    @Test
    void aStatementThatAnswersWaitsForItsCancel() throws SQLException {
        RunningStatements patient = new RunningStatements(Duration.ofSeconds(30));
        AtomicBoolean cancelEnded = new AtomicBoolean();
        StallingDataSource driver = new StallingDataSource(new SingleConnectionDataSource(connection, true), () -> {
            sleep(300);
            cancelEnded.set(true);
            return null;
        });
        Statement slowToCancel = driver.getConnection().createStatement();

        assertThatThrownBy(() -> patient.during("a", "db", slowToCancel, () -> patient.cancel("a")))
                .isInstanceOf(StatementCancelledException.class);

        assertThat(cancelEnded).isTrue();
        assertThat(driver.calls()).doesNotContain("abort");
    }

    /** The timeout SQL Studio keeps itself, for MySQL's driver. */
    @Test
    void aTimeoutEndsTheConnectionThoughTheCancelFails() throws SQLException {
        StallingDataSource driver = new StallingDataSource(new SingleConnectionDataSource(connection, true), () -> {
            throw new SQLException("Too many connections", "08004");
        });
        try (LogCapture log = LogCapture.attach(RunningStatements.class);
                LogCapture hikariLog = LogCapture.attach("com.zaxxer.hikari", null);
                HikariDataSource pool = new SettledHikariDataSource()) {
            pool.setDataSource(driver);
            pool.setMaximumPoolSize(1);
            Statement stalling = pool.getConnection().createStatement();

            CompletableFuture<Throwable> failure = CompletableFuture.supplyAsync(() -> catchThrowable(
                    () -> running.during("a", "db", stalling, 1, () -> stalling.execute(StallingDataSource.STALLING))));

            assertThat(failure).succeedsWithin(Duration.ofSeconds(8)).isInstanceOf(StatementTimedOutException.class);
            assertThat(driver.calls()).contains("abort");
            assertThat(log.events())
                    .singleElement()
                    .satisfies(event -> assertThat(event.getFormattedMessage())
                            .startsWith("The driver could not cancel a statement"));
            assertThat(hikariLog.events())
                    .filteredOn(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
                    .singleElement()
                    .satisfies(event -> assertThat(event.getFormattedMessage()).contains("marked as broken"));
        }
    }

    /** Connector/J's overlapping cancels trip over each other, and it logs that as an error. */
    @Test
    void aRepeatedCancelReachesTheDriverOnlyOnceTheLastOneIsDone() throws SQLException {
        RunningStatements patient = new RunningStatements(Duration.ofSeconds(30));
        AtomicInteger cancels = new AtomicInteger();
        Semaphore mayEnd = new Semaphore(0);
        StallingDataSource driver = new StallingDataSource(new SingleConnectionDataSource(connection, true), () -> {
            cancels.incrementAndGet();
            return mayEnd.tryAcquire(20, TimeUnit.SECONDS);
        });
        Statement slowToCancel = driver.getConnection().createStatement();

        assertThatThrownBy(() -> patient.during("a", "db", slowToCancel, () -> {
                    patient.cancel("a");
                    await().untilAtomic(cancels, equalTo(1));
                    assertThat(patient.cancel("a")).isTrue();
                    sleep(200);
                    assertThat(cancels).hasValue(1);

                    mayEnd.release();
                    await().until(() -> patient.cancel("a") && cancels.get() == 2);
                    mayEnd.release();
                    return 1;
                }))
                .isInstanceOf(StatementCancelledException.class);

        assertThat(cancels).hasValue(2);
    }

    /** jTDS throws an Error from the methods JDBC 4 added. */
    @Test
    void aDriverWithoutUnwrapIsCancelledAllTheSame() throws SQLException {
        AtomicInteger cancels = new AtomicInteger();
        Statement old = StallingDataSource.proxy(Statement.class, (_, method, args) -> switch (method.getName()) {
            case "isWrapperFor", "unwrap" -> throw new AbstractMethodError();
            case "cancel" -> {
                cancels.incrementAndGet();
                yield null;
            }
            default -> StallingDataSource.invoke(statement, method, args);
        });

        assertThat(running.during("a", "db", old, () -> 1)).isEqualTo(1);
        assertThatThrownBy(() -> running.during("a", "db", old, () -> running.cancel("a")))
                .isInstanceOf(StatementCancelledException.class);

        assertThat(cancels).hasValue(1);
    }

    @Test
    void aDriverWithoutAbortIsReported() throws SQLException {
        Connection old = StallingDataSource.proxy(Connection.class, (_, method, args) -> {
            if (method.getName().equals("abort")) {
                throw new AbstractMethodError();
            }
            return StallingDataSource.invoke(connection, method, args);
        });
        Statement unabortable =
                StallingDataSource.proxy(Statement.class, (proxy, method, args) -> switch (method.getName()) {
                    case "getConnection" -> old;
                    case "unwrap" -> proxy;
                    default -> StallingDataSource.invoke(statement, method, args);
                });

        try (LogCapture log = LogCapture.attach(RunningStatements.class)) {
            assertThatThrownBy(() -> running.during("a", "db", unabortable, () -> {
                        running.cancel("a");
                        await().until(() -> !log.events().isEmpty());
                        return 1;
                    }))
                    .isInstanceOf(StatementCancelledException.class);

            assertThat(log.events())
                    .singleElement()
                    .satisfies(event -> assertThat(event.getFormattedMessage())
                            .isEqualTo("The driver could not end a connection: java.lang.AbstractMethodError"));
        }
    }

    private Statement abortable(CountDownLatch aborted) {
        Connection driver = StallingDataSource.proxy(Connection.class, (_, method, args) -> {
            if (method.getName().equals("abort")) {
                aborted.countDown();
            }
            return StallingDataSource.invoke(connection, method, args);
        });
        return StallingDataSource.proxy(Statement.class, (proxy, method, args) -> switch (method.getName()) {
            case "getConnection" -> driver;
            case "unwrap" -> proxy;
            default -> StallingDataSource.invoke(statement, method, args);
        });
    }

    private static void awaitAbort(CountDownLatch aborted) {
        try {
            assertThat(aborted.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    // the query timeout counts whole seconds, so nothing shorter passes one
    private static void sleepPastASecond() {
        sleep(1_050);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
