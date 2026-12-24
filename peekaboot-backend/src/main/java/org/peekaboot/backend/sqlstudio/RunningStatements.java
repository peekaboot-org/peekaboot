package org.peekaboot.backend.sqlstudio;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The statements running now, at most one per data source. A cancel is recorded here, because MySQL answers a
 * cancelled {@code SLEEP} with an ordinary row and the drivers' exceptions do not tell a cancel from a timeout.
 */
public final class RunningStatements {

    private static final Logger log = LoggerFactory.getLogger(RunningStatements.class);

    /** PostgreSQL's driver throws its own timeout as a plain SQLException with this state. */
    private static final String QUERY_CANCELED = "57014";

    /** Drivers turn the seconds into milliseconds, H2 and MySQL in an int. */
    private static final int MAX_TIMEOUT_SECONDS = Integer.MAX_VALUE / 1_000;

    private final Map<String, Claim> claims = new ConcurrentHashMap<>();
    private volatile boolean shuttingDown;

    private final Duration grace;

    public RunningStatements() {
        this(Duration.ofSeconds(2));
    }

    /** {@code grace}: how long the driver has to end a cancelled or timed out statement before its connection ends. */
    RunningStatements(Duration grace) {
        this.grace = grace;
    }

    /** {@code timeout} for a driver: rounded up to whole seconds, because it takes 0 as no timeout at all. */
    public static int timeoutSeconds(Duration timeout) {
        return Math.clamp(timeout.plusNanos(999_999_999).toSeconds(), 1, MAX_TIMEOUT_SECONDS);
    }

    /**
     * Holds the data source for the statements {@code id} runs on it, from before the connection is borrowed until
     * it is back. Throws a {@link StudioBusyException} when it is held already, and a
     * {@link StatementRefusedException} after {@link #shutDown}.
     */
    public Claim claim(String id, String dataSourceName) {
        Claim claim = new Claim(id, dataSourceName);
        if (claims.putIfAbsent(dataSourceName, claim) != null) {
            throw new StudioBusyException();
        }
        // after the claim is in the map, so that a shutdown either finds it there or is seen here
        if (shuttingDown) {
            claim.close();
            throw new StatementRefusedException(
                    "The application is shutting down, so SQL Studio runs no more statements.");
        }
        return claim;
    }

    /**
     * Runs {@code call} on {@code statement} under the claim {@code id} holds, or under one of its own. Throws a
     * {@link StatementCancelledException} once {@link #cancel} was accepted, whatever the driver answered, and a
     * {@link StatementTimedOutException} when its query timeout has passed. A statement the driver does not end in
     * either case loses its connection. A driver's unchecked exception arrives as an SQLException.
     */
    public <T> T during(String id, String dataSourceName, Statement statement, SqlCall<T> call) throws SQLException {
        return during(id, dataSourceName, statement, statement.getQueryTimeout(), call);
    }

    /** With a timeout the statement does not have itself, for a driver whose own is better left alone; 0 for none. */
    // CloseResource: a claim found here is closed by the caller that made it
    @SuppressWarnings("PMD.CloseResource")
    <T> T during(String id, String dataSourceName, Statement statement, int timeoutSeconds, SqlCall<T> call)
            throws SQLException {
        Claim held = claims.get(dataSourceName);
        if (held != null && held.id.equals(id)) {
            return held.run(statement, timeoutSeconds, call);
        }
        try (Claim claim = claim(id, dataSourceName)) {
            T result = claim.run(statement, timeoutSeconds, call);
            claim.finish();
            return result;
        }
    }

    /**
     * Cancels what {@code id} runs, now or as soon as it starts. False when it runs nothing or is past cancelling.
     * After true the run ends in a failure and SQL Studio commits nothing. A driver ignores a cancel that comes just
     * before the statement reaches the server, so a call after that cancel is done sends it again. Does not wait for the
     * driver.
     */
    public boolean cancel(String id) {
        return claims.values().stream()
                .filter(claim -> claim.id.equals(id))
                .findFirst()
                .map(claim -> claim.cancel(StatementCancelledException.BY_USER))
                .orElse(false);
    }

    /**
     * Cancels every statement and refuses each later claim with a {@link StatementRefusedException}, because the
     * application is about to stop. A commit under way goes on. Does not wait for the drivers.
     */
    public void shutDown() {
        shuttingDown = true;
        claims.values().forEach(claim -> claim.cancel(StatementCancelledException.BY_SHUTDOWN));
    }

    /** One data source held for one id. */
    public final class Claim implements AutoCloseable {

        private final String id;
        private final String dataSourceName;

        /** Never held while the driver works, because its cancel can hang for as long as its server does. */
        private final Object lock = new Object();

        private @Nullable Execution running;
        private boolean commitsByItself;
        private boolean mayHaveTakenEffect;
        private @Nullable String cancelled;
        private boolean finished;

        private Claim(String id, String dataSourceName) {
            this.id = id;
            this.dataSourceName = dataSourceName;
        }

        /**
         * Refuses every later cancel, so that a commit after this is never reported as cancelled. Throws a
         * {@link StatementCancelledException} when one was accepted before.
         */
        public void finish() {
            synchronized (lock) {
                requireNotCancelled(null);
                finished = true;
            }
        }

        @Override
        public void close() {
            synchronized (lock) {
                finished = true;
            }
            claims.remove(dataSourceName, this);
        }

        /** Says that the statements to come can commit by themselves, which a cancel or a timeout then mentions. */
        public void mayCommitByItself() {
            synchronized (lock) {
                commitsByItself = true;
            }
        }

        private <T> T run(Statement statement, int timeoutSeconds, SqlCall<T> call) throws SQLException {
            boolean driverTimesOut = statement.getQueryTimeout() > 0;
            Execution execution = Execution.of(statement);
            begin(execution);
            if (timeoutSeconds > 0) {
                stopAfter(Duration.ofSeconds(timeoutSeconds), execution, driverTimesOut);
            }
            long started = System.nanoTime();
            T result;
            try {
                // pgjdbc waits in here for a cancel on its way, so one that hangs holds the run for 10 seconds
                result = callDriver(call);
            } catch (SQLException e) {
                requireNotCancelled(e);
                boolean timeIsUp = timeoutSeconds > 0 && secondsSince(started) >= timeoutSeconds;
                if (execution.timedOut || (timeIsUp && stoppedByTheDriver(e))) {
                    throw new StatementTimedOutException(timeoutSeconds, mayHaveTakenEffect(), e);
                }
                throw e;
            } finally {
                end(execution);
            }
            requireNotCancelled(null);
            if (execution.timedOut) {
                throw new StatementTimedOutException(timeoutSeconds, mayHaveTakenEffect(), null);
            }
            return result;
        }

        private void begin(Execution execution) {
            synchronized (lock) {
                if (running != null) {
                    throw new StudioBusyException();
                }
                requireNotCancelled(null);
                mayHaveTakenEffect = commitsByItself;
                running = execution;
            }
        }

        /** Waits for a cancel on its way, which could hit the connection's next statement, but not past the abort. */
        private void end(Execution execution) {
            boolean interrupted = false;
            synchronized (lock) {
                execution.answered = true;
                while (execution.actionsUnderway > 0 && !execution.aborted) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                running = null;
            }
            execution.ended.countDown();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private void requireNotCancelled(@Nullable SQLException failure) {
            synchronized (lock) {
                if (cancelled != null) {
                    throw new StatementCancelledException(cancelled, mayHaveTakenEffect, failure);
                }
            }
        }

        private boolean mayHaveTakenEffect() {
            synchronized (lock) {
                return mayHaveTakenEffect;
            }
        }

        /** {@code message} is the user's, unless an earlier cancel gave its own. */
        private boolean cancel(String message) {
            synchronized (lock) {
                if (finished) {
                    return false;
                }
                cancelled = Objects.requireNonNullElse(cancelled, message);
                if (running != null) {
                    startCancel(running);
                    abortAfterGrace(running);
                }
                return true;
            }
        }

        private void stopAfter(Duration timeout, Execution execution, boolean driverTimesOut) {
            Thread.startVirtualThread(() -> {
                if (execution.endsWithin(timeout)) {
                    return;
                }
                synchronized (lock) {
                    if (!driverTimesOut && !execution.answered) {
                        execution.timedOut = true;
                        startCancel(execution);
                    }
                }
                abortAfterGrace(execution);
            });
        }

        /**
         * Called with the lock held, so that the statement cannot end before its cancel is counted. One at a time,
         * because Connector/J logs an error when two overlap.
         */
        private void startCancel(Execution execution) {
            if (execution.answered || execution.cancelUnderway) {
                return;
            }
            execution.cancelUnderway = true;
            execution.actionsUnderway++;
            Thread.startVirtualThread(() -> {
                perform(execution, "cancel a statement", execution.statement::cancel);
                synchronized (lock) {
                    execution.cancelUnderway = false;
                }
            });
        }

        /** The drivers' cancel and timeout do nothing while a result is read, which may wait for the server too. */
        private void abortAfterGrace(Execution execution) {
            Thread.startVirtualThread(() -> {
                if (execution.endsWithin(grace)) {
                    return;
                }
                synchronized (lock) {
                    // the connection may be running something else by now
                    if (!execution.equals(running)) {
                        return;
                    }
                    execution.timedOut = true;
                    execution.actionsUnderway++;
                }
                perform(execution, "end a connection", () -> {
                    execution.connection.abort(Runnable::run);
                    synchronized (lock) {
                        execution.aborted = true;
                    }
                });
            });
        }

        private void perform(Execution execution, String what, DriverAction action) {
            try {
                action.run();
            } catch (SQLException | RuntimeException | AbstractMethodError e) {
                log.warn("The driver could not {}: {}", what, DriverFailure.describe(e));
            } finally {
                synchronized (lock) {
                    execution.actionsUnderway--;
                    lock.notifyAll();
                }
            }
        }
    }

    /** One statement at work. The lock of its claim guards what changes. */
    private static final class Execution {

        private final Statement statement;
        private final Connection connection;
        private final CountDownLatch ended = new CountDownLatch(1);
        private int actionsUnderway;
        private boolean cancelUnderway;
        private boolean answered;
        private boolean aborted;
        private volatile boolean timedOut;

        private Execution(Statement statement, Connection connection) {
            this.statement = statement;
            this.connection = connection;
        }

        /**
         * Works on the driver's own statement and connection. Hikari takes a cancel that cannot connect for the end of
         * the running connection, and from then on aborts nothing.
         */
        private static Execution of(Statement statement) throws SQLException {
            Statement drivers = driversOwn(statement);
            return new Execution(drivers, drivers.getConnection());
        }

        private static Statement driversOwn(Statement statement) throws SQLException {
            try {
                return statement.isWrapperFor(Statement.class) ? statement.unwrap(Statement.class) : statement;
            } catch (AbstractMethodError e) {
                // jTDS has neither method, so nothing wraps its statement
                return statement;
            }
        }

        private boolean endsWithin(Duration limit) {
            try {
                return ended.await(limit.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return true;
            }
        }
    }

    @FunctionalInterface
    private interface DriverAction {
        void run() throws SQLException;
    }

    private static long secondsSince(long started) {
        return Duration.ofNanos(System.nanoTime() - started).toSeconds();
    }

    private static <T> T callDriver(SqlCall<T> call) throws SQLException {
        try {
            return call.call();
        } catch (RuntimeException e) {
            throw new SQLException(Objects.requireNonNullElse(e.getMessage(), e.toString()), e);
        }
    }

    private static boolean stoppedByTheDriver(SQLException failure) {
        return failure instanceof SQLTimeoutException || QUERY_CANCELED.equals(failure.getSQLState());
    }
}
