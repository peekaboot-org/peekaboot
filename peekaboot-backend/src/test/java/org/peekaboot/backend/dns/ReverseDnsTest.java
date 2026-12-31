package org.peekaboot.backend.dns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.IntStream;
import javax.naming.CommunicationException;
import javax.naming.NameNotFoundException;
import javax.naming.NoInitialContextException;
import javax.naming.ServiceUnavailableException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.dns.AddressNames.Status;

class ReverseDnsTest {

    private static final String ADDRESS = "192.0.2.5";

    private final ScriptedPtrLookup dns = new ScriptedPtrLookup();
    private final List<String> jdkAsked = new CopyOnWriteArrayList<>();
    private final RecordingScheduler scheduler = new RecordingScheduler();
    private final List<ReverseDns> resolvers = new ArrayList<>();

    @AfterEach
    void closeResolvers() {
        dns.release();
        resolvers.forEach(ReverseDns::close);
        scheduler.shutdownNow();
    }

    /** A JDK name lookup that knows no name: it echoes the literal, as {@code getCanonicalHostName} does. */
    private ReverseDns resolver() {
        return resolver(InetAddress::getHostAddress);
    }

    private ReverseDns resolver(Function<InetAddress, @Nullable String> jdkName) {
        ReverseDns resolver = new ReverseDns(
                dns,
                address -> {
                    jdkAsked.add(address.getHostAddress());
                    return jdkName.apply(address);
                },
                scheduler,
                true);
        resolvers.add(resolver);
        return resolver;
    }

    private static AddressNames settled(ReverseDns resolver, String literal) {
        return await().until(() -> resolver.namesOf(literal), names -> names.status() != Status.PENDING);
    }

    @Test
    void aFirstAskIsPendingAndALaterAskHasTheNames() {
        dns.answer(ADDRESS, "app.example.");
        ReverseDns resolver = resolver();

        assertThat(resolver.namesOf(ADDRESS)).isEqualTo(AddressNames.PENDING);
        assertThat(settled(resolver, ADDRESS)).isEqualTo(new AddressNames(Status.RESOLVED, List.of("app.example")));
    }

    @Test
    void peekingAtAnAddressNeverAskedForStartsNoLookup() {
        ReverseDns resolver = resolver();

        assertThat(resolver.cachedNamesOf(ADDRESS)).isEmpty();
        assertThat(scheduler.getTaskCount()).isZero();
        assertThat(dns.asked()).isEmpty();
        assertThat(resolver.namesOf(ADDRESS)).isEqualTo(AddressNames.PENDING);
    }

    @Test
    void aPeekIsEmptyWhilePendingAndHasTheNamesOnceTheyAreIn() {
        dns.answer(ADDRESS, "app.example.");
        ReverseDns resolver = resolver();
        resolver.namesOf(ADDRESS);
        settled(resolver, ADDRESS);

        assertThat(resolver.cachedNamesOf(ADDRESS)).contains(new AddressNames(Status.RESOLVED, List.of("app.example")));
    }

    @Test
    void allPtrNamesAreKeptWithoutTheTrailingDot() {
        dns.answer(ADDRESS, "a.example.", "b.example.");
        ReverseDns resolver = resolver();
        resolver.namesOf(ADDRESS);

        assertThat(settled(resolver, ADDRESS).names()).containsExactly("a.example", "b.example");
    }

    @Test
    void aFailedTryIsRetriedAfterOneThenTwoSeconds() {
        dns.fail(ADDRESS, new CommunicationException("timed out"))
                .fail(ADDRESS, new ServiceUnavailableException("SERVFAIL"))
                .answer(ADDRESS, "app.example.");
        ReverseDns resolver = resolver();
        resolver.namesOf(ADDRESS);

        assertThat(settled(resolver, ADDRESS).names()).containsExactly("app.example");
        assertThat(dns.triesFor(ADDRESS)).isEqualTo(3);
        assertThat(scheduler.waits()).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    @Test
    void threeFailedTriesEndWithNoNamesAndAreCached() {
        dns.fail(ADDRESS, new CommunicationException("timed out"))
                .fail(ADDRESS, new CommunicationException("timed out"))
                .fail(ADDRESS, new CommunicationException("timed out"))
                .answer(ADDRESS, "too-late.example.");
        ReverseDns resolver = resolver();
        resolver.namesOf(ADDRESS);

        assertThat(settled(resolver, ADDRESS)).isEqualTo(new AddressNames(Status.RESOLVED, List.of()));
        assertThat(resolver.namesOf(ADDRESS)).isEqualTo(new AddressNames(Status.RESOLVED, List.of()));
        assertThat(dns.triesFor(ADDRESS)).isEqualTo(3);
        assertThat(scheduler.waits()).hasSize(2);
        assertThat(jdkAsked).containsExactly(ADDRESS);
    }

    @Test
    void notFoundIsFinalAtOnce() {
        dns.fail(ADDRESS, new NameNotFoundException("NXDOMAIN")).answer(ADDRESS, "never-asked.example.");
        ReverseDns resolver = resolver();
        resolver.namesOf(ADDRESS);

        assertThat(settled(resolver, ADDRESS).names()).isEmpty();
        assertThat(dns.triesFor(ADDRESS)).isEqualTo(1);
        assertThat(scheduler.waits()).isEmpty();
        assertThat(jdkAsked).containsExactly(ADDRESS);
    }

    /** Without jdk.naming.dns every try fails the same way, so retrying only multiplies the wait. */
    @Test
    void aRuntimeWithoutTheDnsProviderAsksTheJdkAtOnce() {
        dns.fail(ADDRESS, new NoInitialContextException("Cannot instantiate class: com.sun.jndi.dns.DnsContextFactory"))
                .answer(ADDRESS, "never-asked.example.");
        ReverseDns resolver = resolver(_ -> "host.local");
        resolver.namesOf(ADDRESS);

        assertThat(settled(resolver, ADDRESS).names()).containsExactly("host.local");
        assertThat(dns.triesFor(ADDRESS)).isEqualTo(1);
        assertThat(scheduler.waits()).isEmpty();
    }

    /** A task dying silently in the pool would leave its address pending and asked about again. */
    @Test
    void aLookupThatThrowsUncheckedSettlesWithNoNames() {
        ReverseDns resolver = resolver(_ -> {
            throw new IllegalStateException("resolver broke");
        });
        resolver.namesOf(ADDRESS);

        assertThat(settled(resolver, ADDRESS)).isEqualTo(new AddressNames(Status.RESOLVED, List.of()));
    }

    @Test
    void theJdkNameFillsInWhenDnsKnowsNone() {
        dns.answer(ADDRESS).answer("192.0.2.6");
        ReverseDns hostsFile = resolver(_ -> "host.local");
        ReverseDns echo = resolver();
        hostsFile.namesOf(ADDRESS);
        echo.namesOf("192.0.2.6");

        assertThat(settled(hostsFile, ADDRESS).names()).containsExactly("host.local");
        assertThat(settled(echo, "192.0.2.6").names()).isEmpty();
    }

    @Test
    void theJdkIsNotAskedWhereDnsHasNames() {
        dns.answer(ADDRESS, "app.example.");
        ReverseDns resolver = resolver(_ -> "host.local");
        resolver.namesOf(ADDRESS);

        assertThat(settled(resolver, ADDRESS).names()).containsExactly("app.example");
        assertThat(jdkAsked).isEmpty();
    }

    @Test
    void aHangingLookupNeverDelaysNamesOf() {
        dns.hold();
        ReverseDns resolver = resolver();

        // namesOf waiting on the held lookup would never return, so any bound tells the two apart
        AddressNames first = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> resolver.namesOf(ADDRESS));
        await().until(dns::running, running -> running == 1);
        AddressNames again = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> resolver.namesOf(ADDRESS));

        assertThat(first).isEqualTo(AddressNames.PENDING);
        assertThat(again).isEqualTo(AddressNames.PENDING);
        assertThat(dns.triesFor(ADDRESS)).isEqualTo(1);
    }

    @Test
    void anAddressIsLookedUpOnceHoweverOftenItIsAsked() {
        dns.answer(ADDRESS, "app.example.");
        ReverseDns resolver = resolver();
        resolver.namesOf(ADDRESS);
        resolver.namesOf(ADDRESS);
        settled(resolver, ADDRESS);
        resolver.namesOf(ADDRESS);

        assertThat(dns.triesFor(ADDRESS)).isEqualTo(1);
    }

    @Test
    void twoSpellingsOfOneAddressShareOneLookup() {
        dns.answer("2001:db8:0:0:0:0:0:1", "v6.example.");
        ReverseDns resolver = resolver();
        resolver.namesOf("2001:db8::1");

        assertThat(settled(resolver, "2001:db8:0:0:0:0:0:1").names()).containsExactly("v6.example");
        assertThat(dns.asked()).containsExactly("2001:db8:0:0:0:0:0:1");
    }

    /** The production pool, not one the test hands in: four of six hanging lookups run, two wait their turn. */
    @Test
    void atMostFourLookupsRunAtOnce() {
        ScheduledThreadPoolExecutor pool = ReverseDns.newLookupPool();
        ReverseDns resolver = new ReverseDns(dns.hold(), InetAddress::getHostAddress, pool, true);
        resolvers.add(resolver);
        List<String> addresses =
                IntStream.rangeClosed(1, 6).mapToObj(i -> "192.0.2." + i).toList();

        addresses.forEach(resolver::namesOf);

        await().until(() -> dns.running() == 4 && pool.getQueue().size() == 2);
        assertThat(pool.getPoolSize()).isEqualTo(4);
        dns.release();
        addresses.forEach(address -> settled(resolver, address));
        assertThat(dns.mostRunningAtOnce()).isEqualTo(4);
        assertThat(dns.threads()).allSatisfy(thread -> {
            assertThat(thread.isDaemon()).isTrue();
            assertThat(thread.getName()).matches("peekaboot-dns-[1-4]");
        });
    }

    @Test
    void offMeansNoLookupAtAll() {
        ReverseDns resolver = new ReverseDns(dns, address -> "host.local", scheduler, false);
        resolvers.add(resolver);

        assertThat(resolver.namesOf(ADDRESS)).isEqualTo(AddressNames.OFF);
        assertThat(resolver.namesOf(ADDRESS)).isEqualTo(AddressNames.OFF);
        assertThat(scheduler.getTaskCount()).isZero();
        assertThat(dns.asked()).isEmpty();
    }

    @Test
    void moreThanTenNamesMarkASharedAddress() {
        String[] eleven = IntStream.rangeClosed(1, 11)
                .mapToObj(i -> "tenant-" + i + ".cloud.example.")
                .toArray(String[]::new);
        dns.answer(ADDRESS, eleven).answer("192.0.2.6", Arrays.copyOf(eleven, 10));
        ReverseDns resolver = resolver();
        resolver.namesOf(ADDRESS);
        resolver.namesOf("192.0.2.6");

        assertThat(settled(resolver, ADDRESS).shared()).isTrue();
        assertThat(settled(resolver, ADDRESS).names()).hasSize(11);
        assertThat(settled(resolver, "192.0.2.6").shared()).isFalse();
    }

    @Test
    void theCacheStopsAtTenTwentyFour() {
        ReverseDns resolver = resolver();
        List<String> cached = IntStream.range(0, 1024)
                .mapToObj(i -> "10.0." + (i / 256) + "." + (i % 256))
                .toList();
        cached.forEach(resolver::namesOf);

        assertThat(resolver.namesOf("10.0.4.0")).isEqualTo(AddressNames.OVERFLOW);
        await().until(() ->
                cached.stream().allMatch(address -> resolver.namesOf(address).status() == Status.RESOLVED));
        assertThat(resolver.namesOf("10.0.4.0")).isEqualTo(AddressNames.OVERFLOW);
        assertThat(dns.asked()).hasSize(1024).doesNotContain("10.0.4.0");
        assertThat(resolver.namesOf("10.0.3.255").status()).isEqualTo(Status.RESOLVED);
    }

    /** A cancelled future never runs, whatever the pool does with its queue afterwards. */
    @Test
    void aStoppedResolverRunsNoPendingRetry() {
        HoldingScheduler holding = new HoldingScheduler();
        dns.fail(ADDRESS, new CommunicationException("timed out")).answer(ADDRESS, "too-late.example.");
        ReverseDns resolver = new ReverseDns(dns, InetAddress::getHostAddress, holding, true);
        resolver.namesOf(ADDRESS);
        await().until(() -> holding.retries().size() == 1);

        resolver.close();

        assertThat(holding.retries())
                .allSatisfy(retry -> assertThat(retry.isCancelled()).isTrue());
        assertThat(dns.triesFor(ADDRESS)).isEqualTo(1);
        assertThat(resolver.namesOf(ADDRESS)).isEqualTo(AddressNames.PENDING);
    }

    @Test
    void closeStopsThePool() {
        ScheduledThreadPoolExecutor pool = ReverseDns.newLookupPool();
        new ReverseDns(dns, InetAddress::getHostAddress, pool, true).close();

        assertThat(pool.isShutdown()).isTrue();
    }

    /** Runs a delayed task at once and keeps its wait, so back-off is asserted without sleeping. */
    private static class RecordingScheduler extends ScheduledThreadPoolExecutor {

        private final List<Duration> waits = new CopyOnWriteArrayList<>();
        private final List<ScheduledFuture<?>> retries = new CopyOnWriteArrayList<>();

        RecordingScheduler() {
            super(4);
        }

        List<Duration> waits() {
            return List.copyOf(waits);
        }

        List<ScheduledFuture<?>> retries() {
            return List.copyOf(retries);
        }

        /** A wait of nothing is the pool's own execute, which goes through here too. */
        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            if (delay == 0) {
                return super.schedule(command, 0, unit);
            }
            waits.add(Duration.of(delay, unit.toChronoUnit()));
            ScheduledFuture<?> retry = super.schedule(command, retryDelayNanos(), TimeUnit.NANOSECONDS);
            retries.add(retry);
            return retry;
        }

        /** Runs a retry at once, so back-off is asserted without waiting it out. */
        long retryDelayNanos() {
            return 0;
        }
    }

    /** Keeps every retry waiting, so a test can stop the resolver while one is pending. */
    private static final class HoldingScheduler extends RecordingScheduler {

        @Override
        long retryDelayNanos() {
            return TimeUnit.DAYS.toNanos(1);
        }
    }
}
