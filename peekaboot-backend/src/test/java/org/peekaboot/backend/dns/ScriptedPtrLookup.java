package org.peekaboot.backend.dns;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import javax.naming.NamingException;

/**
 * A DNS that answers what a test scripted: per address a list of outcomes, taken one per try,
 * and no names once an address has none left. {@link #hold()} makes every lookup wait until
 * {@link #release()}, so a test can watch lookups that hang.
 */
public final class ScriptedPtrLookup implements PtrLookup {

    private final Map<String, Queue<Outcome>> outcomes = new ConcurrentHashMap<>();
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final List<Thread> threads = new CopyOnWriteArrayList<>();
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicInteger mostRunning = new AtomicInteger();
    private volatile CountDownLatch gate = new CountDownLatch(0);
    private volatile List<String> everyOtherAddress = List.of();

    /** The next try for {@code literal} answers these names. */
    public ScriptedPtrLookup answer(String literal, String... names) {
        script(literal, new Names(List.of(names)));
        return this;
    }

    /** The next try for {@code literal} fails with {@code failure}. */
    public ScriptedPtrLookup fail(String literal, NamingException failure) {
        script(literal, new Failure(failure));
        return this;
    }

    /** What an address without a scripted outcome answers. */
    public ScriptedPtrLookup answerEveryOtherAddress(String... names) {
        everyOtherAddress = List.of(names);
        return this;
    }

    /** A resolver over this DNS on the production pool, whose JDK fallback knows no name. Close it after the test. */
    public ReverseDns resolver() {
        return resolver(ReverseDns.newLookupPool());
    }

    /** The same on a pool the test watches: a lookup is a task on it from the moment it is asked for. */
    public ReverseDns resolver(ScheduledExecutorService pool) {
        return new ReverseDns(this, InetAddress::getHostAddress, pool, true);
    }

    public ScriptedPtrLookup hold() {
        gate = new CountDownLatch(1);
        return this;
    }

    public void release() {
        gate.countDown();
    }

    /** The addresses asked for, one entry per try, in the order the tries began. */
    public List<String> asked() {
        return List.copyOf(asked);
    }

    public long triesFor(String literal) {
        return asked.stream().filter(literal::equals).count();
    }

    public int running() {
        return running.get();
    }

    public int mostRunningAtOnce() {
        return mostRunning.get();
    }

    /** The threads the tries ran on. */
    public List<Thread> threads() {
        return List.copyOf(threads);
    }

    @Override
    public List<String> names(InetAddress address) throws NamingException {
        String literal = address.getHostAddress();
        asked.add(literal);
        threads.add(Thread.currentThread());
        mostRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
        try {
            gate.await();
            Queue<Outcome> script = outcomes.get(literal);
            return switch (script == null ? null : script.poll()) {
                case null -> everyOtherAddress;
                case Names answer -> answer.names();
                case Failure failure -> throw failure.exception();
            };
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } finally {
            running.decrementAndGet();
        }
    }

    private void script(String literal, Outcome outcome) {
        outcomes.computeIfAbsent(literal, _ -> new ConcurrentLinkedQueue<>()).add(outcome);
    }

    private sealed interface Outcome {}

    private record Names(List<String> names) implements Outcome {}

    private record Failure(NamingException exception) implements Outcome {}
}
