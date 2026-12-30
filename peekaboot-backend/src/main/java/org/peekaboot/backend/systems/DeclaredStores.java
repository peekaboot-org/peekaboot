package org.peekaboot.backend.systems;

import java.util.List;
import java.util.Optional;

/**
 * Which declared store of a product a span called, for the stores named by their hosts. The rule
 * {@link RedisFactories#of} applies to Redis: a lone declared store is the one, and of several it is the one whose
 * host list holds the span's host, so a replica set or an SRV name is one system however many hosts it spans.
 */
final class DeclaredStores {

    private DeclaredStores() {}

    /** The declared store the span called, else empty, where {@code spanKey} is the span's own key for its host. */
    static Optional<SystemKey> of(List<DeclaredSystem> declared, String product, SystemKey spanKey) {
        List<DeclaredSystem> stores = declared.stream()
                .filter(system -> system.key().isStoreOf(product))
                .toList();
        if (stores.size() == 1) {
            return Optional.of(stores.getFirst().key());
        }
        return stores.stream()
                .filter(store -> store.details().hosts().stream()
                        .anyMatch(host -> SystemKey.store(product, host).equals(spanKey)))
                .map(DeclaredSystem::key)
                .findFirst();
    }
}
