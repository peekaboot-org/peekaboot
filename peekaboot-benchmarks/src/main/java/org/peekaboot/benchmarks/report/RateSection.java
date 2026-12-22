package org.peekaboot.benchmarks.report;

import static org.peekaboot.benchmarks.report.Statistics.fixed;
import static org.peekaboot.benchmarks.report.Statistics.signed;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/**
 * The tables of one request rate: medians with deltas, every repeat, and the invalid runs. A figure from
 * fewer than three valid repeats is marked incomplete and not judged for noise.
 */
final class RateSection {

    private static final double NOISY_SPREAD = 0.10;
    private static final int REQUIRED_REPEATS = 3;
    private static final double MIB = 1024 * 1024;

    /** A delta row: the median of {@code variant} minus the median of {@code reference}. */
    private record Comparison(String variant, String reference) {}

    private static final List<Comparison> COMPARISONS = List.of(
            new Comparison("V1", "V0"),
            new Comparison("V3", "V0"),
            new Comparison("V4", "V0"),
            new Comparison("V3", "V2"));

    /** A table column. Only the checked ones can mark a cell noisy. */
    private record Metric(String header, ToDoubleFunction<RunResult> value, int decimals, boolean noiseChecked) {}

    private static final Metric P99 = new Metric("p99 ms", RunResult::p99Ms, 2, true);
    private static final Metric CPU = new Metric("CPU cores", RunResult::cpuCores, 2, true);

    private static final List<Metric> LATENCY = List.of(
            new Metric("p50 ms", RunResult::p50Ms, 2, false),
            new Metric("p90 ms", RunResult::p90Ms, 2, false),
            P99,
            new Metric("p99.9 ms", RunResult::p999Ms, 2, false),
            new Metric("Errors %", run -> run.errorRate() * 100, 2, false));

    private static final List<Metric> RESOURCES = List.of(
            CPU,
            new Metric("Memory MiB", run -> run.memoryCurrentBytes() / MIB, 1, false),
            new Metric("Anon MiB", run -> run.anonBytes() / MIB, 1, false),
            new Metric("Live heap MiB", run -> run.liveHeapBytes() / MIB, 1, false),
            new Metric("GC pause ms/min", RunResult::gcPauseMsPerMin, 1, false),
            new Metric("GCs", RunResult::gcCount, 0, false),
            new Metric("Alloc MB/s", RunResult::allocMbPerSec, 1, false),
            new Metric("Threads", RunResult::maxThreads, 0, false));

    private final Map<String, List<RunResult>> runsByVariant;
    private final Map<String, List<RunResult>> validByVariant;

    private RateSection(List<RunResult> runs) {
        this.runsByVariant = group(runs);
        this.validByVariant = group(runs.stream().filter(RunResult::valid).toList());
    }

    static String render(int rate, List<RunResult> runsOfRate) {
        return new RateSection(runsOfRate).markdown(rate);
    }

    private static Map<String, List<RunResult>> group(List<RunResult> runs) {
        return runs.stream()
                .sorted(Comparator.comparingInt(RunResult::repeat))
                .collect(Collectors.groupingBy(RunResult::variant, TreeMap::new, Collectors.toList()));
    }

    private String markdown(int rate) {
        StringBuilder markdown = new StringBuilder("## ").append(rate).append(" requests per second\n\n");
        markdown.append("### Latency and errors\n\n")
                .append(medianTable(LATENCY))
                .append('\n');
        markdown.append("### Resources\n\n").append(medianTable(RESOURCES)).append('\n');
        markdown.append("### All runs\n\n").append(runsTable()).append('\n');
        markdown.append(spreadTable()).append('\n');
        markdown.append(invalidList());
        return markdown.toString();
    }

    private String medianTable(List<Metric> metrics) {
        List<String> headers = new ArrayList<>(List.of("n"));
        metrics.forEach(metric -> headers.add(metric.header()));
        StringBuilder table = tableHeader("Variant", headers);
        runsByVariant
                .keySet()
                .forEach(variant ->
                        table.append(row(variant, withCount(validCount(variant), medianCells(variant, metrics)))));
        for (Comparison comparison : COMPARISONS) {
            if (validByVariant.containsKey(comparison.variant())
                    && validByVariant.containsKey(comparison.reference())) {
                table.append(row(
                        comparison.variant() + " - " + comparison.reference(),
                        withCount("", deltaCells(comparison, metrics))));
            }
        }
        return table.toString();
    }

    private String validCount(String variant) {
        return String.valueOf(validByVariant.getOrDefault(variant, List.of()).size());
    }

    private static List<String> withCount(String count, List<String> cells) {
        List<String> row = new ArrayList<>(List.of(count));
        row.addAll(cells);
        return row;
    }

    private List<String> medianCells(String variant, List<Metric> metrics) {
        return metrics.stream().map(metric -> medianCell(variant, metric)).toList();
    }

    private String medianCell(String variant, Metric metric) {
        List<Double> values = valuesOf(variant, metric);
        if (values.isEmpty()) {
            return "-";
        }
        String median = fixed(Statistics.median(values), metric.decimals());
        if (values.size() < REQUIRED_REPEATS) {
            return median + " incomplete";
        }
        return metric.noiseChecked() && Statistics.spread(values) > NOISY_SPREAD ? median + " noisy" : median;
    }

    private List<String> deltaCells(Comparison comparison, List<Metric> metrics) {
        return metrics.stream()
                .map(metric -> {
                    List<Double> reference = valuesOf(comparison.reference(), metric);
                    List<Double> compared = valuesOf(comparison.variant(), metric);
                    if (reference.isEmpty() || compared.isEmpty()) {
                        return "-";
                    }
                    double base = Statistics.median(reference);
                    double delta = Statistics.median(compared) - base;
                    String percent = base == 0 ? "n/a" : signed(delta / base * 100, 1) + "%";
                    String cell = signed(delta, metric.decimals()) + " (" + percent + ")";
                    return Math.min(reference.size(), compared.size()) < REQUIRED_REPEATS ? cell + " incomplete" : cell;
                })
                .toList();
    }

    private List<Double> valuesOf(String variant, Metric metric) {
        return validByVariant.getOrDefault(variant, List.of()).stream()
                .map(run -> metric.value().applyAsDouble(run))
                .filter(value -> !Double.isNaN(value))
                .toList();
    }

    private String runsTable() {
        StringBuilder table = tableHeader("Variant", List.of("Repeat", "p99 ms", "p99.9 ms", "CPU cores", "Status"));
        runsByVariant.values().stream()
                .flatMap(List::stream)
                .forEach(run -> table.append(row(
                        run.variant(),
                        List.of(
                                String.valueOf(run.repeat()),
                                run.valid() ? fixed(run.p99Ms(), 2) : "-",
                                run.valid() && !Double.isNaN(run.p999Ms()) ? fixed(run.p999Ms(), 2) : "-",
                                run.valid() ? fixed(run.cpuCores(), 2) : "-",
                                run.valid() ? "ok" : "invalid"))));
        return table.toString();
    }

    private String spreadTable() {
        StringBuilder table = new StringBuilder("Spread over the repeats, (max - min) / median:\n\n");
        table.append(tableHeader("Variant", List.of("n", "p99", "CPU")));
        validByVariant
                .keySet()
                .forEach(variant -> table.append(row(
                        variant, List.of(validCount(variant), spreadCell(variant, P99), spreadCell(variant, CPU)))));
        return table.toString();
    }

    private String spreadCell(String variant, Metric metric) {
        List<Double> values = valuesOf(variant, metric);
        if (values.isEmpty()) {
            return "-";
        }
        String spread = fixed(Statistics.spread(values) * 100, 1) + "%";
        return values.size() < REQUIRED_REPEATS ? spread + " incomplete" : spread;
    }

    private String invalidList() {
        List<String> lines = runsByVariant.values().stream()
                .flatMap(List::stream)
                .filter(run -> !run.valid())
                .map(run -> "- " + run.variant() + " repeat " + run.repeat() + ": "
                        + String.join("; ", run.invalidReasons()))
                .toList();
        return lines.isEmpty() ? "" : "Invalid runs, left out of the medians:\n\n" + String.join("\n", lines) + "\n";
    }

    private static StringBuilder tableHeader(String first, List<String> headers) {
        StringBuilder table = new StringBuilder(row(first, headers));
        table.append("|---").append("|---:".repeat(headers.size())).append("|\n");
        return table;
    }

    private static String row(String first, List<String> cells) {
        return "| " + first + " | " + String.join(" | ", cells) + " |\n";
    }
}
