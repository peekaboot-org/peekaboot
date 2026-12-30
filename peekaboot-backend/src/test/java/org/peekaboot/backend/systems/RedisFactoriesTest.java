package org.peekaboot.backend.systems;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.health.HealthConnection.Host;

class RedisFactoriesTest {

    private static RedisFactories.Factory factory(String bean, String host, int port, Integer database) {
        return new RedisFactories.Factory(
                bean, List.of(new Host(host, port)), database, SystemKey.storeFactory("redis", bean));
    }

    private static Map<String, String> peer(String address, String port) {
        return Map.of("db.system", "redis", "net.sock.peer.addr", address, "net.sock.peer.port", port);
    }

    @Test
    void aLoneFactoryIsTheOneWhateverThePeer() {
        RedisFactories.Factory only = factory("cache", "cache", 6379, 2);

        assertThat(RedisFactories.of(List.of(only), 1, peer("elsewhere", "1"))).contains(only);
    }

    @Test
    void ofSeveralItIsTheOnlyOneConfiguredWithThePeer() {
        RedisFactories.Factory cache = factory("cache", "cache", 6379, 2);
        RedisFactories.Factory sessions = factory("sessions", "LOCALHOST", 55001, 5);

        assertThat(RedisFactories.of(List.of(cache, sessions), 2, peer("localhost", "55001")))
                .contains(sessions);
    }

    @Test
    void severalFactoriesOnThePeerGiveNone() {
        RedisFactories.Factory one = factory("one", "localhost", 55001, 2);
        RedisFactories.Factory two = factory("two", "localhost", 55001, 5);

        assertThat(RedisFactories.of(List.of(one, two), 2, peer("localhost", "55001")))
                .isEmpty();
    }

    @Test
    void anUndescribedFactoryMayShareThePeerSoNoneIsChosen() {
        RedisFactories.Factory described = factory("one", "localhost", 55001, 2);

        assertThat(RedisFactories.of(List.of(described), 2, peer("localhost", "55001")))
                .isEmpty();
    }

    @Test
    void theServerTagsServeASpanWithoutPeerTags() {
        RedisFactories.Factory cache = factory("cache", "cache", 6379, 2);
        RedisFactories.Factory other = factory("other", "other", 6380, 5);
        Map<String, String> tags = Map.of("db.system", "redis", "server.address", "other", "server.port", "6380");

        assertThat(RedisFactories.of(List.of(cache, other), 2, tags)).contains(other);
    }

    @Test
    void noFactoryAtAllGivesNone() {
        assertThat(RedisFactories.of(List.of(), 0, peer("localhost", "1"))).isEmpty();
    }
}
