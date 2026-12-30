package org.peekaboot.backend.systems.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.health.HealthConnection;
import org.peekaboot.backend.domain.health.HealthConnection.Host;
import org.peekaboot.backend.domain.health.RedisConnection;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.RedisFactories;
import org.peekaboot.backend.systems.SystemKey;

class RedisSystemsTest {

    private final Map<String, HealthConnection> connections = new LinkedHashMap<>();

    private final HealthConnectionSource redisSource = new HealthConnectionSource() {
        @Override
        public String component() {
            return "redis";
        }

        @Override
        public Map<String, HealthConnection> connections() {
            return connections;
        }
    };

    private final RedisSystems systems = new RedisSystems(() -> List.of(redisSource));

    @Test
    void eachFactoryIsADeclaredStore() {
        connections.put("cacheFactory", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        connections.put("sessionFactory", new RedisConnection(List.of(new Host("session", 6380)), 0));

        List<DeclaredSystem> declared = systems.read();

        assertThat(declared)
                .extracting(DeclaredSystem::key)
                .containsExactly(
                        SystemKey.storeFactory("redis", "cacheFactory"),
                        SystemKey.storeFactory("redis", "sessionFactory"));
        assertThat(declared.getFirst().details().product()).isEqualTo("Redis");
        assertThat(declared.getFirst().details().bean()).isEqualTo("cacheFactory");
        assertThat(declared.getFirst().details().hosts()).containsExactly("cache:6379");
    }

    @Test
    void aFactoryKeepsItsHostsAndDatabaseIndexForMatchingSpans() {
        connections.put("cacheFactory", new RedisConnection(List.of(new Host("cache", 6379)), 2));
        connections.put("clusterFactory", new RedisConnection(List.of(new Host("node", 7000)), null));

        assertThat(systems.factories())
                .containsExactly(
                        new RedisFactories.Factory(
                                "cacheFactory",
                                List.of(new Host("cache", 6379)),
                                2,
                                SystemKey.storeFactory("redis", "cacheFactory")),
                        new RedisFactories.Factory(
                                "clusterFactory",
                                List.of(new Host("node", 7000)),
                                null,
                                SystemKey.storeFactory("redis", "clusterFactory")));
    }

    @Test
    void anApplicationWithoutRedisDeclaresNothing() {
        assertThat(new RedisSystems(List::of).read()).isEmpty();
    }
}
