package org.peekaboot.benchmarks.report;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** One row per run, with every figure of the {@link RunResult}. */
final class SummaryCsv {

    private static final String HEADER = "variant,rate,repeat,p50Ms,p90Ms,p99Ms,p999Ms,errorRate,cpuCores,"
            + "memoryCurrentBytes,anonBytes,liveHeapBytes,gcPauseMsPerMin,gcCount,allocMbPerSec,maxThreads,"
            + "valid,invalidReasons";

    private SummaryCsv() {}

    static String render(List<RunResult> runs) {
        return HEADER + "\n" + runs.stream().map(run -> row(run) + "\n").collect(Collectors.joining());
    }

    private static String row(RunResult run) {
        return String.join(
                ",",
                run.variant(),
                String.valueOf(run.rate()),
                String.valueOf(run.repeat()),
                number(run.p50Ms()),
                number(run.p90Ms()),
                number(run.p99Ms()),
                number(run.p999Ms()),
                number(run.errorRate()),
                number(run.cpuCores()),
                String.valueOf(run.memoryCurrentBytes()),
                String.valueOf(run.anonBytes()),
                String.valueOf(run.liveHeapBytes()),
                number(run.gcPauseMsPerMin()),
                String.valueOf(run.gcCount()),
                number(run.allocMbPerSec()),
                String.valueOf(run.maxThreads()),
                String.valueOf(run.valid()),
                quoted(String.join("; ", run.invalidReasons())));
    }

    private static String number(double value) {
        return Double.isNaN(value) ? "" : String.format(Locale.ROOT, "%s", value);
    }

    private static String quoted(String text) {
        return text.contains(",") || text.contains("\"") ? '"' + text.replace("\"", "\"\"") + '"' : text;
    }
}
