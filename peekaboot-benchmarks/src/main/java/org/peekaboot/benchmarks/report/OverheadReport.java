package org.peekaboot.benchmarks.report;

import static org.peekaboot.benchmarks.report.Statistics.fixed;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns the session directory that {@code overhead/bench.sh} writes into {@code summary.csv} and
 * {@code report.md}.
 */
public final class OverheadReport {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final double STARTUP_PERCENTILE = 0.9;
    private static final String LEGEND = """
            Variants:

            - V0: the application as it is.
            - V1: with the Peekaboot starter, no settings.
            - V2: with Spring Boot's OpenTelemetry starter, every trace sampled, no exporter.
            - V3: with the Peekaboot starter enabled.
            - V4: V3 with 10% of the traces sampled.
            """;

    private static final Pattern STARTUP_FILE_NAME = Pattern.compile("(\\w+)-\\d+\\.txt");

    /** The complete runs, and the missing files of each incomplete run directory by its name. */
    private record SessionRuns(List<RunResult> complete, Map<String, List<String>> incomplete) {}

    private OverheadReport() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: OverheadReport <sessionDir> <outDir>");
        }
        write(Path.of(args[0]), Path.of(args[1]));
    }

    public static void write(Path sessionDir, Path outDir) throws IOException {
        SessionRuns runs = readRuns(sessionDir.resolve("runs"));
        Files.createDirectories(outDir);
        Files.writeString(outDir.resolve("summary.csv"), SummaryCsv.render(runs.complete()));
        StringBuilder report =
                new StringBuilder("# Overhead report\n\n").append(LEGEND).append('\n');
        report.append(ratesSection(runs.complete()));
        if (!runs.incomplete().isEmpty()) {
            report.append('\n').append(incompleteList(runs.incomplete()));
        }
        Path startup = sessionDir.resolve("startup");
        if (Files.isDirectory(startup)) {
            report.append('\n').append(startupSection(startup));
        }
        Path jmh = sessionDir.resolve("jmh/results.json");
        if (Files.exists(jmh)) {
            report.append('\n').append(jmhSection(jmh));
        }
        Files.writeString(outDir.resolve("report.md"), report);
    }

    private static SessionRuns readRuns(Path runsDir) throws IOException {
        try (Stream<Path> dirs = Files.list(runsDir)) {
            List<Path> runDirs = dirs.filter(Files::isDirectory).toList();
            List<RunResult> runs = new ArrayList<>();
            Map<String, List<String>> incomplete = new TreeMap<>();
            for (Path runDir : runDirs) {
                List<String> missing = RunResultReader.missingFiles(runDir);
                if (missing.isEmpty()) {
                    runs.add(RunResultReader.read(runDir));
                } else {
                    incomplete.put(Objects.requireNonNull(runDir.getFileName()).toString(), missing);
                }
            }
            runs.sort(Comparator.comparing(RunResult::variant)
                    .thenComparingInt(RunResult::rate)
                    .thenComparingInt(RunResult::repeat));
            return new SessionRuns(runs, incomplete);
        }
    }

    private static String incompleteList(Map<String, List<String>> incomplete) {
        return incomplete.entrySet().stream()
                .map(run -> "- " + run.getKey() + ": no " + String.join(", ", run.getValue()) + "\n")
                .collect(Collectors.joining("", "Incomplete runs, left out of every table:\n\n", ""));
    }

    static String ratesSection(List<RunResult> runs) {
        return runs.stream()
                .collect(Collectors.groupingBy(RunResult::rate, TreeMap::new, Collectors.toList()))
                .entrySet()
                .stream()
                .map(rate -> RateSection.render(rate.getKey(), rate.getValue()))
                .collect(Collectors.joining("\n"));
    }

    static String startupSection(Path startupDir) throws IOException {
        Map<String, List<Properties>> byVariant = new TreeMap<>();
        try (Stream<Path> files = Files.list(startupDir)) {
            for (Path file : files.toList()) {
                Matcher name = STARTUP_FILE_NAME.matcher(
                        Objects.requireNonNull(file.getFileName()).toString());
                if (!name.matches()) {
                    continue;
                }
                Properties measured = new Properties();
                try (Reader reader = Files.newBufferedReader(file)) {
                    measured.load(reader);
                }
                byVariant
                        .computeIfAbsent(name.group(1), variant -> new ArrayList<>())
                        .add(measured);
            }
        }
        StringBuilder section = new StringBuilder("## Startup\n\n");
        section.append("| Variant | Starts | wall_ms median | wall_ms p90 | boot_s median | boot_s p90 |\n");
        section.append("|---|---:|---:|---:|---:|---:|\n");
        byVariant.forEach((variant, starts) -> {
            List<Double> wall = column(starts, "wall_ms");
            List<Double> boot = column(starts, "boot_s");
            section.append(tableRow(
                    variant,
                    String.valueOf(starts.size()),
                    fixed(Statistics.median(wall), 0),
                    fixed(Statistics.percentile(wall, STARTUP_PERCENTILE), 0),
                    fixed(Statistics.median(boot), 2),
                    fixed(Statistics.percentile(boot, STARTUP_PERCENTILE), 2)));
        });
        return section.toString();
    }

    private static String tableRow(String... cells) {
        return "| " + String.join(" | ", cells) + " |\n";
    }

    private static List<Double> column(List<Properties> starts, String key) {
        return starts.stream()
                .map(start -> Double.parseDouble(start.getProperty(key)))
                .toList();
    }

    static String jmhSection(Path resultsJson) throws IOException {
        StringBuilder section = new StringBuilder("## JMH\n\n| Benchmark | Score ± error | Unit |\n|---|---:|---|\n");
        for (JsonNode result : JSON.readTree(resultsJson.toFile())) {
            JsonNode metric = result.path("primaryMetric");
            section.append(tableRow(
                    result.path("benchmark").asString(),
                    fixed(number(metric.path("score")), 2) + " ± " + fixed(number(metric.path("scoreError")), 2),
                    metric.path("scoreUnit").asString()));
        }
        return section.toString();
    }

    /** JMH writes a score it cannot compute, such as the error of a single iteration, as the string "NaN". */
    private static double number(JsonNode node) {
        return node.isNumber() ? node.doubleValue() : Double.parseDouble(node.asString());
    }
}
