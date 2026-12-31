package org.peekaboot.backend.dns;

import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.naming.NameNotFoundException;
import javax.naming.NamingException;
import javax.naming.NoInitialContextException;
import org.jspecify.annotations.Nullable;

/**
 * The names of every address the dashboard shows, the app's own and its callers'. Lookups run
 * in the background, so {@link #namesOf} never waits on DNS: an address reads
 * {@link AddressNames#PENDING} until its names are in. Each address gets at most three tries,
 * 1 s and then 2 s apart, and its answer, names or none, is kept for the run. Where DNS knows no
 * name, the JDK's own lookup is asked once, which keeps the names a hosts file or mDNS gives.
 */
public final class ReverseDns {

    static final int LOOKUPS_AT_ONCE = 4;
    static final int CAPACITY = 1024;
    private static final List<Duration> WAITS_BEFORE_RETRY = List.of(Duration.ofSeconds(1), Duration.ofSeconds(2));

    private static final AddressNames NO_NAMES = new AddressNames(AddressNames.Status.RESOLVED, List.of());

    private final PtrLookup lookup;
    private final Function<InetAddress, @Nullable String> jdkName;
    private final ScheduledExecutorService executor;
    private final boolean enabled;
    private final Map<String, AddressNames> known = new ConcurrentHashMap<>();
    private final Object admission = new Object();
    private final Set<Future<?>> pendingRetries = ConcurrentHashMap.newKeySet();

    ReverseDns(
            PtrLookup lookup,
            Function<InetAddress, @Nullable String> jdkName,
            ScheduledExecutorService executor,
            boolean enabled) {
        this.lookup = lookup;
        this.jdkName = jdkName;
        this.executor = executor;
        this.enabled = enabled;
    }

    /**
     * The resolver that asks DNS through JNDI on four daemon threads, {@code peekaboot-dns-N}.
     *
     * @param enabled {@code peekaboot.reverse-dns.enabled}
     */
    public static ReverseDns start(boolean enabled) {
        return new ReverseDns(new JndiPtrLookup(), InetAddress::getCanonicalHostName, newLookupPool(), enabled);
    }

    /** The pool's size is what caps the lookups in flight; a retry waits in its queue, holding no thread. */
    static ScheduledThreadPoolExecutor newLookupPool() {
        return new ScheduledThreadPoolExecutor(
                LOOKUPS_AT_ONCE,
                Thread.ofPlatform().daemon().name("peekaboot-dns-", 1).factory());
    }

    /**
     * What is known about the names of {@code literal} now. The first ask starts the lookup.
     *
     * @throws IllegalArgumentException where {@code literal} is no IP address
     */
    public AddressNames namesOf(String literal) {
        if (!enabled) {
            return AddressNames.OFF;
        }
        InetAddress address = InetAddress.ofLiteral(literal);
        // one spelling per address, so ::1 and 0:0:0:0:0:0:0:1 share a lookup
        String key = address.getHostAddress();
        AddressNames names = known.get(key);
        if (names != null) {
            return names;
        }
        synchronized (admission) {
            names = known.get(key);
            if (names != null) {
                return names;
            }
            if (known.size() >= CAPACITY) {
                return AddressNames.OVERFLOW;
            }
            known.put(key, AddressNames.PENDING);
        }
        executor.execute(() -> lookUp(key, address, 1));
        return AddressNames.PENDING;
    }

    /**
     * The answer already in for {@code literal}, empty while it is pending, off, or never asked for. Unlike
     * {@link #namesOf} it never starts a lookup.
     *
     * @throws IllegalArgumentException where {@code literal} is no IP address
     */
    public Optional<AddressNames> cachedNamesOf(String literal) {
        return Optional.ofNullable(known.get(InetAddress.ofLiteral(literal).getHostAddress()))
                .filter(names -> names.status() == AddressNames.Status.RESOLVED);
    }

    public void close() {
        pendingRetries.forEach(retry -> retry.cancel(false));
        executor.shutdownNow();
    }

    /** A task that dies in the pool is silent, so whatever it throws settles the address with no names. */
    private void lookUp(String key, InetAddress address, int tryNumber) {
        try {
            attempt(key, address, tryNumber);
        } catch (RuntimeException e) {
            known.put(key, NO_NAMES);
        }
    }

    private void attempt(String key, InetAddress address, int tryNumber) {
        try {
            settle(key, address, lookup.names(address));
        } catch (NameNotFoundException | NoInitialContextException e) {
            // final: DNS has no such name, or the runtime was linked without jdk.naming.dns
            settle(key, address, List.of());
        } catch (NamingException e) {
            if (tryNumber > WAITS_BEFORE_RETRY.size()) {
                settle(key, address, List.of());
            } else {
                pendingRetries.removeIf(Future::isDone);
                pendingRetries.add(executor.schedule(
                        () -> lookUp(key, address, tryNumber + 1),
                        WAITS_BEFORE_RETRY.get(tryNumber - 1).toMillis(),
                        TimeUnit.MILLISECONDS));
            }
        }
    }

    private void settle(String key, InetAddress address, List<String> ptrNames) {
        List<String> names = ptrNames.isEmpty()
                ? jdkNames(address)
                : ptrNames.stream().map(ReverseDns::withoutTrailingDot).toList();
        known.put(key, new AddressNames(AddressNames.Status.RESOLVED, names));
    }

    private List<String> jdkNames(InetAddress address) {
        String name = jdkName.apply(address);
        return name == null || name.equals(address.getHostAddress()) ? List.of() : List.of(name);
    }

    private static String withoutTrailingDot(String name) {
        return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
    }
}
