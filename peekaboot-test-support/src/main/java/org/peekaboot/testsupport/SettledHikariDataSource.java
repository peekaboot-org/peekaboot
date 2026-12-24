package org.peekaboot.testsupport;

import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.Field;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;

/**
 * A pool that waits for its evicted connections to be gone before it closes. The thread that closes one refills the
 * pool afterwards, for which it needs the monitor {@code HikariPool.shutdown()} holds while waiting for that thread. A
 * close in that moment takes ten seconds and ends in the WARN "Timed-out waiting for close connection executor to
 * shutdown" (HikariCP 7.0.2).
 */
public final class SettledHikariDataSource extends HikariDataSource {

    @Override
    public void close() {
        if (getHikariPoolMXBean() != null && !isClosed()) {
            awaitEvictedConnections();
        }
        super.close();
    }

    // CloseResource: the pool shuts its executor down itself
    @SuppressWarnings("PMD.CloseResource")
    private void awaitEvictedConnections() {
        try {
            Object pool = read(HikariDataSource.class, "pool", this);
            ExecutorService closer = (ExecutorService) read(pool.getClass(), "closeConnectionExecutor", pool);
            Thread ranOn;
            do {
                // its one thread works in order, and only a full queue makes the caller run the task
                ranOn = closer.submit(Thread::currentThread).get();
            } while (ranOn.equals(Thread.currentThread()));
        } catch (ReflectiveOperationException | ExecutionException e) {
            throw new IllegalStateException("Cannot wait for the evicted connections", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // AvoidAccessibilityAlteration: Hikari shows neither its pool nor the pool's executors
    @SuppressWarnings("PMD.AvoidAccessibilityAlteration")
    private static Object read(Class<?> type, String name, Object target) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
