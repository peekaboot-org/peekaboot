package org.peekaboot.backend.systems;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.health.HealthConnection;
import org.peekaboot.backend.domain.health.RedisConnection;
import org.peekaboot.backend.tracing.tags.CallTargetTags;

/** Which of the app's Redis connection factories a span used. */
public final class RedisFactories {

    /**
     * One Redis connection factory the configuration describes.
     *
     * @param database the index, null for a cluster
     */
    public record Factory(
            String bean,
            List<HealthConnection.Host> hosts,
            @Nullable Integer database,
            SystemKey key) {

        public Factory {
            hosts = List.copyOf(hosts);
        }
    }

    private RedisFactories() {}

    /** The factories the Redis health connections describe, by bean name. */
    public static List<Factory> describedBy(Map<String, HealthConnection> connections) {
        return connections.entrySet().stream()
                .filter(entry -> entry.getValue() instanceof RedisConnection)
                .map(entry -> {
                    RedisConnection connection = (RedisConnection) entry.getValue();
                    return new Factory(
                            entry.getKey(),
                            connection.hosts(),
                            connection.database(),
                            SystemKey.storeFactory("redis", entry.getKey()));
                })
                .toList();
    }

    /**
     * The one factory the span can have used, else empty. A lone factory is the one. Of several, it is the only one
     * configured with the span's peer, and only while every factory bean is described ({@code factoryBeanCount}),
     * since an undescribed one may share that peer.
     */
    public static Optional<Factory> of(List<Factory> factories, int factoryBeanCount, Map<String, String> tags) {
        if (factories.size() != factoryBeanCount) {
            return Optional.empty();
        }
        List<Factory> candidates = factories.stream()
                .filter(factory -> factories.size() == 1 || hasPeer(factory, tags))
                .toList();
        return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
    }

    /** Compared literally: a factory's host name is not resolved, which would be network I/O while serving. */
    private static boolean hasPeer(Factory factory, Map<String, String> tags) {
        String address = tags.get(CallTargetTags.REDIS_PEER_ADDRESS);
        Integer port = HostPorts.positivePort(tags.get(CallTargetTags.REDIS_PEER_PORT));
        if (address == null) {
            address = tags.get(CallTargetTags.SERVER_ADDRESS);
            port = HostPorts.positivePort(tags.get(CallTargetTags.SERVER_PORT));
        }
        String peerAddress = address;
        Integer peerPort = port;
        return peerAddress != null
                && peerPort != null
                && factory.hosts().stream()
                        .anyMatch(
                                host -> host.hostname().equalsIgnoreCase(peerAddress) && peerPort.equals(host.port()));
    }
}
