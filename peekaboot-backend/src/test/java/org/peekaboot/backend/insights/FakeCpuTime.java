package org.peekaboot.backend.insights;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** A CPU-time counter in nanoseconds that a test advances by the share of the processors it wants used. */
final class FakeCpuTime {

    private final AtomicLong nanos = new AtomicLong();

    FakeCpuTime(MeterRegistry registry, String meterName) {
        // the counter reads a field, never a local: Micrometer holds function meters' state weakly
        FunctionCounter.builder(meterName, nanos, AtomicLong::doubleValue)
                .baseUnit("ns")
                .register(registry);
    }

    /** Adds the CPU time that {@code utilization} of the processors uses over {@code elapsedMs}. */
    void use(double utilization, long elapsedMs) {
        double processors = Runtime.getRuntime().availableProcessors();
        nanos.addAndGet((long) (utilization * processors * TimeUnit.MILLISECONDS.toNanos(elapsedMs)));
    }
}
