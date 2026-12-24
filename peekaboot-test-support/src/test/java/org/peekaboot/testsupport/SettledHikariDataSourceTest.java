package org.peekaboot.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class SettledHikariDataSourceTest {

    private final CountDownLatch driverCloses = new CountDownLatch(1);
    private final CountDownLatch driverMayClose = new CountDownLatch(1);

    @Test
    void waitsForAnEvictedConnectionBeforeItCloses() throws Exception {
        try (LogCapture log = LogCapture.attach("com.zaxxer.hikari", null)) {
            SettledHikariDataSource pool = new SettledHikariDataSource();
            pool.setDataSource(driver());
            pool.setMaximumPoolSize(1);
            pool.evictConnection(pool.getConnection());
            assertThat(driverCloses.await(10, TimeUnit.SECONDS)).isTrue();

            Thread closing = Thread.ofPlatform().start(pool::close);
            await().until(() ->
                    closing.getState() == Thread.State.WAITING || closing.getState() == Thread.State.TIMED_WAITING);
            boolean closedTooEarly = pool.isClosed();
            driverMayClose.countDown();
            closing.join(TimeUnit.SECONDS.toMillis(10));

            assertThat(closedTooEarly).isFalse();
            assertThat(pool.isClosed()).isTrue();
            assertThat(log.events()).noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
        }
    }

    @Test
    void closesAPoolThatNeverStarted() {
        SettledHikariDataSource pool = new SettledHikariDataSource();

        assertThatCode(pool::close).doesNotThrowAnyException();

        assertThat(pool.isClosed()).isTrue();
    }

    private DataSource driver() {
        return stub(DataSource.class, method -> switch (method) {
            case "getConnection" -> connection();
            case "getLoginTimeout" -> 10;
            default -> null;
        });
    }

    private Connection connection() {
        return stub(Connection.class, method -> switch (method) {
            case "close" -> {
                driverCloses.countDown();
                driverMayClose.await();
                yield null;
            }
            case "isValid", "getAutoCommit" -> true;
            case "isClosed", "isReadOnly" -> false;
            case "getTransactionIsolation", "getNetworkTimeout" -> 0;
            default -> null;
        });
    }

    private static <T> T stub(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(
                type.getClassLoader(), new Class<?>[] {type}, (_, method, _) -> answer.to(method.getName())));
    }

    @FunctionalInterface
    private interface Answer {
        Object to(String method) throws Exception;
    }
}
