package org.peekaboot.backend.testsupport;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/** A nanosecond ticker that answers the readings it was given, one per read, in order. */
public final class ScriptedTicker {

    private ScriptedTicker() {}

    public static LongSupplier of(long... readings) {
        AtomicInteger next = new AtomicInteger();
        return () -> readings[next.getAndIncrement()];
    }
}
