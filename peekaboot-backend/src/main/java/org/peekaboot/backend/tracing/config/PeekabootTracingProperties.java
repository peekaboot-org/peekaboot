package org.peekaboot.backend.tracing.config;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationUnit;
import org.springframework.boot.diagnostics.FailureAnalyzedException;

@ConfigurationProperties(prefix = "peekaboot.tracing")
public class PeekabootTracingProperties {

    /** Whether the in-memory trace store is created at all. */
    private boolean enabled = true;

    /** Observation of tasks handed to Spring's task executors. */
    private Async async = new Async();

    /** Observation of the application's @EventListener methods. */
    private EventListeners eventListeners = new EventListeners();

    /** SQL bind-value capture. */
    private BindParameters bindParameters = new BindParameters();

    /** Maximum number of traces held in the All bucket, oldest evicted first; at least 1. */
    private int maxTraces = 1000;

    /** Maximum deduplicated spans retained per trace; at least 1. */
    private int maxSpansPerTrace = 500;

    /** Maximum traces held in the Errors bucket; 0 keeps none. */
    private int maxErrorTraces = 100;

    /** Maximum traces held in the Slow bucket; 0 keeps none. */
    private int maxSlowTraces = 100;

    /** Duration, background async work excluded, at or above which a trace enters the Slow bucket. A bare number is milliseconds. */
    @DurationUnit(ChronoUnit.MILLIS)
    private Duration slowTraceThreshold = Duration.ofSeconds(1);

    /**
     * A span's self time, its duration minus what its child spans cover, at or above which it gets the SLOW
     * issue. A JDBC connection child covers only its wait for the pool and the time after its commit or
     * rollback, which is that connection's own self time. A bare number is milliseconds.
     */
    @DurationUnit(ChronoUnit.MILLIS)
    private Duration slowSpanThreshold = Duration.ofMillis(100);

    /** A span's self time at or above which it gets VERY_SLOW instead of SLOW. A bare number is milliseconds. */
    @DurationUnit(ChronoUnit.MILLIS)
    private Duration verySlowSpanThreshold = Duration.ofMillis(500);

    /** A database query span's duration at or above which it gets the SLOW_QUERY issue. A bare number is milliseconds. */
    @DurationUnit(ChronoUnit.MILLIS)
    private Duration slowQueryThreshold = Duration.ofMillis(50);

    /** A JDBC connection that sits unused this long at a stretch while it is held gets the CONNECTION_HELD issue. A bare number is milliseconds. */
    @DurationUnit(ChronoUnit.MILLIS)
    private Duration heldConnectionThreshold = Duration.ofMillis(100);

    /** Identical statements, literals ignored, among a span's direct children, or under a JDBC {@code connection} child, that give the span the REPEATED_QUERY issue; at least 2. */
    private int repeatedQueryThreshold = 5;

    /** Maximum correlated log entries retained per trace; 0 keeps none. */
    private int maxLogsPerTrace = 500;

    /** Log lines written outside any trace that are kept for the log search, oldest dropped first; 0 keeps none. */
    private int maxUntracedLogs = 1000;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Async getAsync() {
        return async;
    }

    public void setAsync(Async async) {
        this.async = async;
    }

    public EventListeners getEventListeners() {
        return eventListeners;
    }

    public void setEventListeners(EventListeners eventListeners) {
        this.eventListeners = eventListeners;
    }

    public BindParameters getBindParameters() {
        return bindParameters;
    }

    public void setBindParameters(BindParameters bindParameters) {
        this.bindParameters = bindParameters;
    }

    public int getMaxTraces() {
        return maxTraces;
    }

    /** Rejected below 1 while binding, because at 0 the All bucket evicts every trace as it is opened. */
    public void setMaxTraces(int maxTraces) {
        this.maxTraces = atLeast(1, "max-traces", maxTraces);
    }

    public int getMaxSpansPerTrace() {
        return maxSpansPerTrace;
    }

    /** Rejected below 1 while binding, because at 0 a trace evicts every span as it arrives. */
    public void setMaxSpansPerTrace(int maxSpansPerTrace) {
        this.maxSpansPerTrace = atLeast(1, "max-spans-per-trace", maxSpansPerTrace);
    }

    public int getMaxErrorTraces() {
        return maxErrorTraces;
    }

    /** Rejected below 0 while binding; at 0 the Errors bucket lists no trace. */
    public void setMaxErrorTraces(int maxErrorTraces) {
        this.maxErrorTraces = atLeast(0, "max-error-traces", maxErrorTraces);
    }

    public int getMaxSlowTraces() {
        return maxSlowTraces;
    }

    /** Rejected below 0 while binding; at 0 the Slow bucket lists no trace. */
    public void setMaxSlowTraces(int maxSlowTraces) {
        this.maxSlowTraces = atLeast(0, "max-slow-traces", maxSlowTraces);
    }

    public Duration getSlowTraceThreshold() {
        return slowTraceThreshold;
    }

    public void setSlowTraceThreshold(Duration slowTraceThreshold) {
        this.slowTraceThreshold = atLeastOneMillisecond("slow-trace-threshold", slowTraceThreshold);
    }

    public Duration getSlowSpanThreshold() {
        return slowSpanThreshold;
    }

    public void setSlowSpanThreshold(Duration slowSpanThreshold) {
        this.slowSpanThreshold = atLeastOneMillisecond("slow-span-threshold", slowSpanThreshold);
    }

    public Duration getVerySlowSpanThreshold() {
        return verySlowSpanThreshold;
    }

    public void setVerySlowSpanThreshold(Duration verySlowSpanThreshold) {
        this.verySlowSpanThreshold = atLeastOneMillisecond("very-slow-span-threshold", verySlowSpanThreshold);
    }

    public Duration getSlowQueryThreshold() {
        return slowQueryThreshold;
    }

    public void setSlowQueryThreshold(Duration slowQueryThreshold) {
        this.slowQueryThreshold = atLeastOneMillisecond("slow-query-threshold", slowQueryThreshold);
    }

    public Duration getHeldConnectionThreshold() {
        return heldConnectionThreshold;
    }

    public void setHeldConnectionThreshold(Duration heldConnectionThreshold) {
        this.heldConnectionThreshold = atLeastOneMillisecond("held-connection-threshold", heldConnectionThreshold);
    }

    /** Refuses a very slow span threshold below the slow one, which would make a span very slow before it is slow. */
    public void validate() {
        if (verySlowSpanThreshold.compareTo(slowSpanThreshold) < 0) {
            throw new FailureAnalyzedException(
                    "peekaboot.tracing.very-slow-span-threshold (" + verySlowSpanThreshold.toMillis()
                            + "ms) is below peekaboot.tracing.slow-span-threshold (" + slowSpanThreshold.toMillis()
                            + "ms), so a span would be very slow before it is slow.",
                    "Set peekaboot.tracing.very-slow-span-threshold to at least"
                            + " peekaboot.tracing.slow-span-threshold.");
        }
    }

    public int getRepeatedQueryThreshold() {
        return repeatedQueryThreshold;
    }

    /** Rejected below 2 while binding, because at 1 every span that ran a query would report it as repeated. */
    public void setRepeatedQueryThreshold(int repeatedQueryThreshold) {
        this.repeatedQueryThreshold = atLeast(2, "repeated-query-threshold", repeatedQueryThreshold);
    }

    public int getMaxLogsPerTrace() {
        return maxLogsPerTrace;
    }

    /** Rejected below 0 while binding; at 0 a trace keeps no line. */
    public void setMaxLogsPerTrace(int maxLogsPerTrace) {
        this.maxLogsPerTrace = atLeast(0, "max-logs-per-trace", maxLogsPerTrace);
    }

    public int getMaxUntracedLogs() {
        return maxUntracedLogs;
    }

    /** Rejected below 0 while binding, since a negative ring size names nothing. */
    public void setMaxUntracedLogs(int maxUntracedLogs) {
        this.maxUntracedLogs = atLeast(0, "max-untraced-logs", maxUntracedLogs);
    }

    /** A value below {@code floor} fails the binding with the key and the value it was given. */
    private static int atLeast(int floor, String key, int value) {
        if (value < floor) {
            throw new IllegalArgumentException(
                    "peekaboot.tracing." + key + " must be at least " + floor + " (" + value + " configured)");
        }
        return value;
    }

    /** Every comparison runs in whole milliseconds, so a finer threshold would read as 0 and mark everything slow. */
    private static Duration atLeastOneMillisecond(String key, Duration value) {
        if (value == null || value.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException(
                    "peekaboot.tracing." + key + " must be at least 1ms (" + value + " configured)");
        }
        return value;
    }

    public static class Async {

        /** Whether Peekaboot observes tasks handed to Spring's task executors. */
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class EventListeners {

        /** Whether Peekaboot observes the application's @EventListener methods. */
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class BindParameters {

        /**
         * Records each SQL statement's bind values on its query span, where the Queries view shows them and a trace
         * exporter sends them unmasked. On for a local run or a test, off on a deployment.
         */
        private Boolean enabled;

        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
