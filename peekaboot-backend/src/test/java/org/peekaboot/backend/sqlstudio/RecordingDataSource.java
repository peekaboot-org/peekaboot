package org.peekaboot.backend.sqlstudio;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Hands out H2 connections that keep a read-only flag, as other drivers' do and H2's do not. Records the calls,
 * the settings a connection was closed with, and fails the methods a test names.
 */
public final class RecordingDataSource extends DelegatingDataSource {

    private final boolean autoCommit;
    private final boolean readOnly;
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Map<String, Throwable> failing = new ConcurrentHashMap<>();
    private final Map<String, Object> metaData = new ConcurrentHashMap<>();
    private volatile @Nullable Boolean autoCommitWhenClosed;
    private volatile @Nullable Boolean readOnlyWhenClosed;

    public RecordingDataSource(DataSource h2, boolean autoCommit, boolean readOnly) {
        super(h2);
        this.autoCommit = autoCommit;
        this.readOnly = readOnly;
    }

    public RecordingDataSource failing(String method) {
        return failing(method, new SQLException(method + " failed"));
    }

    public RecordingDataSource failing(String method, Throwable failure) {
        failing.put(method, failure);
        return this;
    }

    /** Has the connections' metadata name another URL and database. */
    public RecordingDataSource reporting(String url, String databaseProductName) {
        metaData.put("getURL", url);
        metaData.put("getDatabaseProductName", databaseProductName);
        return this;
    }

    public List<String> calls() {
        return calls;
    }

    boolean autoCommitWhenClosed() {
        return Objects.requireNonNull(autoCommitWhenClosed, "not closed");
    }

    boolean readOnlyWhenClosed() {
        return Objects.requireNonNull(readOnlyWhenClosed, "not closed");
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection connection = super.getConnection();
        connection.setAutoCommit(autoCommit);
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, new Handler(connection));
    }

    private final class Handler implements InvocationHandler {

        private final Connection connection;
        private boolean currentlyReadOnly = readOnly;

        Handler(Connection connection) {
            this.connection = connection;
        }

        @Override
        public @Nullable Object invoke(Object proxy, Method method, Object @Nullable [] args) throws Throwable {
            String name = method.getName();
            calls.add(name);
            Throwable failure = failing.get(name);
            if (failure != null) {
                throw failure;
            }
            switch (name) {
                case "isReadOnly" -> {
                    return currentlyReadOnly;
                }
                case "setReadOnly" -> {
                    currentlyReadOnly = (boolean) Objects.requireNonNull(args)[0];
                    return null;
                }
                case "close" -> {
                    if (!connection.isClosed()) {
                        autoCommitWhenClosed = connection.getAutoCommit();
                        readOnlyWhenClosed = currentlyReadOnly;
                    }
                }
                case "getMetaData" -> {
                    if (!metaData.isEmpty()) {
                        return reportedMetaData();
                    }
                }
                default -> {
                    // the rest is H2's
                }
            }
            return invokeOn(connection, method, args);
        }

        private DatabaseMetaData reportedMetaData() throws SQLException {
            DatabaseMetaData h2s = connection.getMetaData();
            return (DatabaseMetaData) Proxy.newProxyInstance(
                    DatabaseMetaData.class.getClassLoader(),
                    new Class<?>[] {DatabaseMetaData.class},
                    (_, method, args) -> metaData.containsKey(method.getName())
                            ? metaData.get(method.getName())
                            : invokeOn(h2s, method, args));
        }
    }

    private static @Nullable Object invokeOn(Object target, Method method, Object @Nullable [] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
