package org.peekaboot.benchmarks.jmh;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.peekaboot.backend.tracing.capture.PeekabootLogbackAppender;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;
import org.slf4j.LoggerFactory;

/**
 * {@link PeekabootLogbackAppender} per line, each of {@link OwnerLogEvents} logged under its own span. The events are
 * built up front, because Logback builds an event once for all its appenders and building it is not what the
 * appender adds.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(2)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@State(Scope.Thread)
public class LogCaptureBenchmark {

    /** More than the store's default 1,000 traces, so each line opens a new trace and no trace reaches its line cap. */
    private static final int EVENTS = 2048;

    private final TraceCapture capture = new TraceCapture();
    private final LoggingEvent[] plainEvents = new LoggingEvent[EVENTS];
    private final LoggingEvent[] failedEvents = new LoggingEvent[EVENTS];
    private int next;

    private PeekabootLogbackAppender appender;

    @Setup
    public void setUp() {
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        appender = capture.logbackAppender(loggerContext);

        OwnerLogEvents events = new OwnerLogEvents(loggerContext);
        for (int i = 0; i < EVENTS; i++) {
            plainEvents[i] = events.ownersFound();
            failedEvents[i] = events.ownerNotFound();
        }
    }

    @TearDown
    public void tearDown() {
        appender.stop();
    }

    @Benchmark
    public void plainEvent() {
        next = (next + 1) & (EVENTS - 1);
        appender.doAppend(plainEvents[next]);
    }

    @Benchmark
    public void eventWithException() {
        next = (next + 1) & (EVENTS - 1);
        appender.doAppend(failedEvents[next]);
    }

    InMemoryTraceStore store() {
        return capture.store();
    }
}
