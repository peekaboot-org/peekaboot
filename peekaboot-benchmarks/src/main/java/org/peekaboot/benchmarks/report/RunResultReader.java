package org.peekaboot.benchmarks.report;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads one run directory of a session, named {@code <variant>-<rate>-<repeat>}. */
public final class RunResultReader {

    private static final Pattern RUN_DIR_NAME = Pattern.compile("(\\w+)-(\\d+)-(\\d+)");
    private static final Pattern HEAP_USED = Pattern.compile("\\bused (\\d+)K\\b");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final double MICROS_PER_SECOND = 1e6;
    private static final double SECONDS_PER_MINUTE = 60;
    private static final double BYTES_PER_MB = 1e6;
    // bench.sh judges validity from k6-exit and app.log, so a run without them was never checked.
    private static final List<String> RESULT_FILES = List.of(
            "k6-summary.json",
            "k6-exit",
            "cpu-before.time",
            "cpu-after.time",
            "cpu-before.stat",
            "cpu-after.stat",
            "memory.current",
            "memory.stat",
            "heap-info.txt",
            "app.jfr",
            "app.log");

    private RunResultReader() {}

    /** The files a finished run writes that the run directory lacks, as a run aborted part-way leaves it. */
    public static List<String> missingFiles(Path runDir) {
        return RESULT_FILES.stream()
                .filter(file -> !Files.exists(runDir.resolve(file)))
                .toList();
    }

    public static RunResult read(Path runDir) throws IOException {
        Matcher name = RUN_DIR_NAME.matcher(
                Objects.requireNonNull(runDir.getFileName()).toString());
        if (!name.matches()) {
            throw new IllegalArgumentException("Run directory " + runDir + " is not named <variant>-<rate>-<repeat>");
        }
        JsonNode summary = JSON.readTree(runDir.resolve("k6-summary.json").toFile());
        JsonNode duration = summary.path("metrics").path("http_req_duration");
        double windowSeconds = windowSeconds(runDir);
        JfrStatistics jfr = JfrStatistics.read(runDir.resolve("app.jfr"));
        return new RunResult(
                name.group(1),
                Integer.parseInt(name.group(2)),
                Integer.parseInt(name.group(3)),
                duration.path("med").asDouble(Double.NaN),
                duration.path("p(90)").asDouble(Double.NaN),
                duration.path("p(99)").asDouble(Double.NaN),
                duration.path("p(99.9)").asDouble(Double.NaN),
                summary.path("metrics").path("http_req_failed").path("value").asDouble(Double.NaN),
                cpuCores(runDir, windowSeconds),
                Long.parseLong(
                        Files.readString(runDir.resolve("memory.current")).strip()),
                keyedValues(runDir.resolve("memory.stat")).get("anon"),
                liveHeapBytes(runDir.resolve("heap-info.txt")),
                jfr.gcPauseMillis() / (windowSeconds / SECONDS_PER_MINUTE),
                jfr.gcCount(),
                jfr.allocatedBytes() / BYTES_PER_MB / windowSeconds,
                jfr.maxThreads(),
                invalidReasons(runDir));
    }

    private static double windowSeconds(Path runDir) throws IOException {
        return time(runDir, "after") - time(runDir, "before");
    }

    private static double time(Path runDir, String when) throws IOException {
        return Double.parseDouble(
                Files.readString(runDir.resolve("cpu-" + when + ".time")).strip());
    }

    private static double cpuCores(Path runDir, double windowSeconds) throws IOException {
        long usedMicros = cpuUsageMicros(runDir, "after") - cpuUsageMicros(runDir, "before");
        return usedMicros / (windowSeconds * MICROS_PER_SECOND);
    }

    private static long cpuUsageMicros(Path runDir, String when) throws IOException {
        return keyedValues(runDir.resolve("cpu-" + when + ".stat")).get("usage_usec");
    }

    private static Map<String, Long> keyedValues(Path file) throws IOException {
        Map<String, Long> values = new HashMap<>();
        for (String line : Files.readAllLines(file)) {
            String[] keyAndValue = line.split(" ", 2);
            values.put(keyAndValue[0], Long.parseLong(keyAndValue[1]));
        }
        return values;
    }

    private static long liveHeapBytes(Path heapInfo) throws IOException {
        Matcher used = HEAP_USED.matcher(Files.readString(heapInfo));
        if (!used.find()) {
            throw new IllegalArgumentException("No heap usage in " + heapInfo);
        }
        return Long.parseLong(used.group(1)) * 1024;
    }

    private static List<String> invalidReasons(Path runDir) throws IOException {
        Path invalid = runDir.resolve("invalid");
        return Files.exists(invalid) ? Files.readAllLines(invalid) : List.of();
    }
}
