package org.peekaboot.benchmarks.report;

import java.util.List;

/**
 * The figures of one measured run, as read from its run directory. A figure the session did not
 * record is {@code NaN}.
 */
public record RunResult(
        String variant,
        int rate,
        int repeat,
        double p50Ms,
        double p90Ms,
        double p99Ms,
        double p999Ms,
        double errorRate,
        double cpuCores,
        long memoryCurrentBytes,
        long anonBytes,
        long liveHeapBytes,
        double gcPauseMsPerMin,
        long gcCount,
        double allocMbPerSec,
        int maxThreads,
        List<String> invalidReasons) {

    public RunResult {
        invalidReasons = List.copyOf(invalidReasons);
    }

    public boolean valid() {
        return invalidReasons.isEmpty();
    }
}
