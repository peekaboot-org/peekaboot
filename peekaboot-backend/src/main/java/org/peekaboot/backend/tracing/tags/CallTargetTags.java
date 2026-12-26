package org.peekaboot.backend.tracing.tags;

/** The keys, as measured on real spans, a call's target is read from. */
public final class CallTargetTags {

    /** A SQL statement's server, present only with the OpenTelemetry JDBC instrumentation. */
    public static final String SERVER_ADDRESS = "server.address";

    /** {@code -1} where the driver has no port, as H2 in memory. */
    public static final String SERVER_PORT = "server.port";

    public static final String DATABASE_NAMESPACE = "db.namespace";

    /** Where a Redis client span connected; it never names a database index. */
    public static final String REDIS_PEER_ADDRESS = "net.sock.peer.addr";

    public static final String REDIS_PEER_PORT = "net.sock.peer.port";

    /** A producer's topic. */
    public static final String MESSAGING_DESTINATION = "messaging.destination.name";

    /** A consumer's topic. */
    public static final String MESSAGING_SOURCE = "messaging.source.name";

    private CallTargetTags() {}
}
