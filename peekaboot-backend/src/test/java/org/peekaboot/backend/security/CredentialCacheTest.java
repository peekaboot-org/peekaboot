package org.peekaboot.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.testsupport.MovableClock;

class CredentialCacheTest {

    private static final String HEADER = "Basic b3JkZXJzLWFkbWluOnMzY3JldA==";

    @Test
    void isKnownGoodIsFalseUntilTheHeaderIsRemembered() {
        var cache = new CredentialCache(Duration.ofMinutes(5), Clock.systemUTC());

        assertThat(cache.isKnownGood(HEADER)).isFalse();

        cache.remember(HEADER);

        assertThat(cache.isKnownGood(HEADER)).isTrue();
    }

    @Test
    void isKnownGoodDistinguishesHeaders() {
        var cache = new CredentialCache(Duration.ofMinutes(5), Clock.systemUTC());
        cache.remember(HEADER);

        assertThat(cache.isKnownGood("Basic b3RoZXI6d3Jvbmc=")).isFalse();
    }

    @Test
    void isKnownGoodForgetsAnEntryOnceItsTtlHasPassed() {
        var clock = new MovableClock(Instant.parse("2026-09-11T08:00:00Z"));
        var cache = new CredentialCache(Duration.ofMinutes(5), clock);
        cache.remember(HEADER);

        clock.advance(Duration.ofMinutes(4));
        assertThat(cache.isKnownGood(HEADER)).isTrue();

        clock.advance(Duration.ofMinutes(2));
        assertThat(cache.isKnownGood(HEADER)).isFalse();
    }

    @Test
    void rememberEvictsTheLeastRecentlyUsedEntryAtTheBound() {
        var cache = new CredentialCache(Duration.ofMinutes(5), Clock.systemUTC());
        for (int i = 0; i < CredentialCache.MAX_ENTRIES; i++) {
            cache.remember("Basic header-" + i);
        }

        // touching header-0 makes header-1 the least recently used, not header-0
        assertThat(cache.isKnownGood("Basic header-0")).isTrue();

        cache.remember("Basic header-" + CredentialCache.MAX_ENTRIES);

        assertThat(cache.isKnownGood("Basic header-1")).isFalse();
        assertThat(cache.isKnownGood("Basic header-0")).isTrue();
        assertThat(cache.isKnownGood("Basic header-" + CredentialCache.MAX_ENTRIES))
                .isTrue();
    }
}
