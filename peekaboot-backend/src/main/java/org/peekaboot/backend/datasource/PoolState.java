package org.peekaboot.backend.datasource;

/** A connection pool at one moment. {@code waiting} counts threads, the other numbers connections. */
public record PoolState(int idle, int active, int waiting, int total, int max, boolean autoCommit, IdleLevel level) {}
