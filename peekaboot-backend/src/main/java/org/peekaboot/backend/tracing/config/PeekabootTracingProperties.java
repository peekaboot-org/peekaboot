package org.peekaboot.backend.tracing.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "peekaboot.tracing")
public class PeekabootTracingProperties {

    /** Whether the in-memory trace store is created at all. */
    private boolean enabled = true;

    /** Whether Peekaboot observes tasks handed to Spring's task executors; on unless set to false. */
    private boolean async = true;

    /** Whether Peekaboot observes the application's @EventListener methods; on unless set to false. */
    private boolean eventListeners = true;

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

    /** Duration in milliseconds, background async work excluded, at or above which a trace enters the Slow bucket. */
    private long slowTraceThresholdMs = 1000;

    /** A span's self time in milliseconds, its duration minus what its child spans cover, at or above which it gets the SLOW issue. */
    private long slowSpanThresholdMs = 100;

    /** A span's self time in milliseconds at or above which it gets VERY_SLOW instead of SLOW. */
    private long verySlowSpanThresholdMs = 500;

    /** A database query span's duration in milliseconds at or above which it gets the SLOW_QUERY issue. */
    private long slowQueryThresholdMs = 50;

    /** Identical statements, literals ignored, among a span's direct children that give the span the REPEATED_QUERY issue; at least 2. */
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

    public boolean isAsync() {
        return async;
    }

    public void setAsync(boolean async) {
        this.async = async;
    }

    public boolean isEventListeners() {
        return eventListeners;
    }

    public void setEventListeners(boolean eventListeners) {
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

    public long getSlowTraceThresholdMs() {
        return slowTraceThresholdMs;
    }

    public void setSlowTraceThresholdMs(long slowTraceThresholdMs) {
        this.slowTraceThresholdMs = slowTraceThresholdMs;
    }

    public long getSlowSpanThresholdMs() {
        return slowSpanThresholdMs;
    }

    public void setSlowSpanThresholdMs(long slowSpanThresholdMs) {
        this.slowSpanThresholdMs = slowSpanThresholdMs;
    }

    public long getVerySlowSpanThresholdMs() {
        return verySlowSpanThresholdMs;
    }

    public void setVerySlowSpanThresholdMs(long verySlowSpanThresholdMs) {
        this.verySlowSpanThresholdMs = verySlowSpanThresholdMs;
    }

    public long getSlowQueryThresholdMs() {
        return slowQueryThresholdMs;
    }

    public void setSlowQueryThresholdMs(long slowQueryThresholdMs) {
        this.slowQueryThresholdMs = slowQueryThresholdMs;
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

    public static class BindParameters {

        /**
         * Records each SQL statement's bind values on its query span, where the Queries view shows them and a trace
         * exporter sends them unmasked. Defaulted from the launch context: on for a local run or a test, off on a
         * deployment.
         */
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
