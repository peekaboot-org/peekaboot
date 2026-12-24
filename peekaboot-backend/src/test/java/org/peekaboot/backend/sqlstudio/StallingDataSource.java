package org.peekaboot.backend.sqlstudio;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * A driver whose server stops answering: {@link #STALLING} returns only when its own connection is aborted, and an
 * aborted connection refuses everything, as the network drivers' do and H2's does not. The rest is H2.
 */
final class StallingDataSource extends DelegatingDataSource {

    static final String STALLING = "select 'stall'";

    private final Callable<?> cancel;
    private final CountDownLatch stalled = new CountDownLatch(1);
    private final Set<Connection> open = ConcurrentHashMap.newKeySet();
    private final List<String> calls = new CopyOnWriteArrayList<>();

    /** {@code cancel} is what cancelling a statement does. */
    StallingDataSource(DataSource h2, Callable<?> cancel) {
        super(h2);
        this.cancel = cancel;
    }

    /** Opened once the stalling statement runs. */
    CountDownLatch stalled() {
        return stalled;
    }

    /** The connections neither closed nor aborted. */
    int open() {
        return open.size();
    }

    /** What was called on the connections. */
    List<String> calls() {
        return calls;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection h2 = super.getConnection();
        open.add(h2);
        return proxy(Connection.class, new ConnectionHandler(h2));
    }

    static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    /** Calls the method on {@code target} and throws what it throws. */
    static @Nullable Object invoke(Object target, Method method, Object @Nullable [] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private final class ConnectionHandler implements InvocationHandler {

        private final Connection h2;
        private final CountDownLatch aborted = new CountDownLatch(1);
        private volatile boolean stalling;

        ConnectionHandler(Connection h2) {
            this.h2 = h2;
        }

        @Override
        public @Nullable Object invoke(Object proxy, Method method, Object @Nullable [] args) throws Throwable {
            String name = method.getName();
            calls.add(name);
            if (name.equals("close") && stalling) {
                // a driver's close waits for the running statement
                aborted.await();
            }
            if (name.equals("abort") || name.equals("close")) {
                open.remove(h2);
                h2.close();
                aborted.countDown();
                return null;
            }
            if (aborted.getCount() == 0 && !name.equals("isClosed") && method.getDeclaringClass() != Object.class) {
                throw new SQLException("connection closed", "08003");
            }
            Object answer = StallingDataSource.invoke(h2, method, args);
            return answer instanceof Statement statement
                    ? proxy(Statement.class, new StatementHandler((Connection) proxy, statement, this))
                    : answer;
        }
    }

    private final class StatementHandler implements InvocationHandler {

        private final Connection connection;
        private final Statement h2;
        private final ConnectionHandler handler;

        StatementHandler(Connection connection, Statement h2, ConnectionHandler handler) {
            this.connection = connection;
            this.h2 = h2;
            this.handler = handler;
        }

        @Override
        public @Nullable Object invoke(Object proxy, Method method, Object @Nullable [] args) throws Throwable {
            switch (method.getName()) {
                case "getConnection" -> {
                    return connection;
                }
                case "unwrap" -> {
                    return proxy;
                }
                case "cancel" -> {
                    return cancel.call();
                }
                case "execute" -> {
                    if (args != null && STALLING.equals(args[0])) {
                        handler.stalling = true;
                        stalled.countDown();
                        handler.aborted.await();
                        throw new SQLException("connection aborted", "08006");
                    }
                }
                default -> {
                    // the rest is H2's
                }
            }
            return StallingDataSource.invoke(h2, method, args);
        }
    }
}
