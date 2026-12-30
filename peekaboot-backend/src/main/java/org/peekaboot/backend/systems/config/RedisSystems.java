package org.peekaboot.backend.systems.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.domain.health.HealthConnection;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.DeclaredSystemsReader;
import org.peekaboot.backend.systems.HostPorts;
import org.peekaboot.backend.systems.RedisFactories;
import org.peekaboot.backend.systems.SystemDetails;

/** The Redis connection factories the Redis health connections describe, one data store each. */
public final class RedisSystems implements DeclaredSystemsReader {

    private static final String COMPONENT = "redis";

    private final Supplier<List<HealthConnectionSource>> sources;

    public RedisSystems(Supplier<List<HealthConnectionSource>> sources) {
        this.sources = sources;
    }

    @Override
    public List<DeclaredSystem> read() {
        return factories().stream().map(RedisSystems::declared).toList();
    }

    /** What span classification needs of the same factories. */
    public List<RedisFactories.Factory> factories() {
        Map<String, HealthConnection> connections = new LinkedHashMap<>();
        sources.get().stream()
                .filter(source -> COMPONENT.equals(source.component()))
                .forEach(source -> connections.putAll(source.connections()));
        return RedisFactories.describedBy(connections);
    }

    private static DeclaredSystem declared(RedisFactories.Factory factory) {
        SystemDetails details = SystemDetails.empty()
                .withProduct(SystemNames.displayName("redis"))
                .withBean(factory.bean())
                .withHosts(factory.hosts().stream().map(HostPorts::format).toList());
        return new DeclaredSystem(factory.key(), details);
    }
}
