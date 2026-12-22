package org.peekaboot.benchmarks.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OverheadReportTest {

    private static RunResult run(String variant, int repeat, double p99Ms, double cpuCores) {
        return new RunResult(
                variant,
                20,
                repeat,
                5,
                10,
                p99Ms,
                Double.NaN,
                0,
                cpuCores,
                400_000_000L,
                350_000_000L,
                40_000_000L,
                50,
                4,
                3,
                31,
                List.of());
    }

    private static RunResult invalid(String variant, int repeat, double p99Ms, String reason) {
        RunResult valid = run(variant, repeat, p99Ms, 1);
        return new RunResult(
                valid.variant(),
                valid.rate(),
                valid.repeat(),
                valid.p50Ms(),
                valid.p90Ms(),
                valid.p99Ms(),
                valid.p999Ms(),
                valid.errorRate(),
                valid.cpuCores(),
                valid.memoryCurrentBytes(),
                valid.anonBytes(),
                valid.liveHeapBytes(),
                valid.gcPauseMsPerMin(),
                valid.gcCount(),
                valid.allocMbPerSec(),
                valid.maxThreads(),
                List.of(reason));
    }

    private static RunResult withP999(RunResult run, double p999Ms) {
        return new RunResult(
                run.variant(),
                run.rate(),
                run.repeat(),
                run.p50Ms(),
                run.p90Ms(),
                run.p99Ms(),
                p999Ms,
                run.errorRate(),
                run.cpuCores(),
                run.memoryCurrentBytes(),
                run.anonBytes(),
                run.liveHeapBytes(),
                run.gcPauseMsPerMin(),
                run.gcCount(),
                run.allocMbPerSec(),
                run.maxThreads(),
                run.invalidReasons());
    }

    private static List<RunResult> threeRepeats(String variant, double p99Ms, double cpuCores) {
        return List.of(
                run(variant, 1, p99Ms, cpuCores), run(variant, 2, p99Ms, cpuCores), run(variant, 3, p99Ms, cpuCores));
    }

    private static String spreadRow(String markdown, String label) {
        return rowOf(markdown.substring(markdown.indexOf("Spread over the repeats")), label);
    }

    private static String rowOf(String markdown, String label) {
        return markdown.lines()
                .filter(line -> line.startsWith("| " + label + " |"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row " + label + " in\n" + markdown));
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> paths = Files.walk(from)) {
            for (Path path : paths.toList()) {
                Path target = to.resolve(from.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    @Test
    void medianOfThreeIsTheMiddleValue() {
        String markdown =
                OverheadReport.ratesSection(List.of(run("V0", 1, 30, 1), run("V0", 2, 10, 1), run("V0", 3, 20, 1)));

        assertThat(rowOf(markdown, "V0")).contains("| 20.00 ");
    }

    @Test
    void spreadOfElevenPercentMarksTheCellNoisy() {
        String markdown =
                OverheadReport.ratesSection(List.of(run("V0", 1, 95, 1), run("V0", 2, 100, 1), run("V0", 3, 106, 1)));

        assertThat(rowOf(markdown, "V0")).contains("100.00 noisy");
    }

    @Test
    void spreadOfNinePercentIsNotNoisy() {
        String markdown =
                OverheadReport.ratesSection(List.of(run("V0", 1, 96, 1), run("V0", 2, 100, 1), run("V0", 3, 105, 1)));

        assertThat(markdown).doesNotContain("noisy").doesNotContain("incomplete");
        assertThat(rowOf(markdown, "V0")).startsWith("| V0 | 3 | ");
    }

    @Test
    void cpuSpreadAlsoMarksTheCellNoisy() {
        String markdown = OverheadReport.ratesSection(
                List.of(run("V0", 1, 100, 0.95), run("V0", 2, 100, 1.0), run("V0", 3, 100, 1.06)));

        assertThat(markdown).contains("| V0 | 3 | 1.00 noisy |").doesNotContain("100.00 noisy");
    }

    @Test
    void anInvalidRunIsListedAndLeftOutOfTheMedian() {
        String markdown = OverheadReport.ratesSection(
                List.of(run("V3", 1, 10, 1), run("V3", 2, 20, 1), invalid("V3", 3, 777.77, "k6 exit code 99")));

        assertThat(rowOf(markdown, "V3")).contains("| 15.00 ");
        assertThat(markdown).contains("- V3 repeat 3: k6 exit code 99").doesNotContain("777.77");
    }

    @Test
    void deltasAreVariantMinusBaselineWithSigns() {
        String markdown =
                OverheadReport.ratesSection(List.of(run("V0", 1, 20, 1), run("V3", 1, 25, 1), run("V4", 1, 18, 1)));

        assertThat(rowOf(markdown, "V3 - V0")).contains("+5.00 (+25.0%)");
        assertThat(rowOf(markdown, "V4 - V0")).contains("-2.00 (-10.0%)");
    }

    @Test
    void thereIsOneSectionPerRateInAscendingOrder() {
        RunResult slow = new RunResult("V0", 100, 1, 5, 10, 33, Double.NaN, 0, 1, 1, 1, 1, 1, 1, 1, 1, List.of());
        String markdown = OverheadReport.ratesSection(List.of(slow, run("V0", 1, 20, 1)));

        assertThat(markdown.indexOf("## 20 requests per second"))
                .isNotNegative()
                .isLessThan(markdown.indexOf("## 100 requests per second"));
    }

    @Test
    void startupTableGivesMedianAndP90PerVariant() throws IOException, URISyntaxException {
        String markdown =
                OverheadReport.startupSection(RunResultReaderTest.session().resolve("startup"));

        assertThat(rowOf(markdown, "V0")).isEqualTo("| V0 | 2 | 8184 | 8309 | 6.78 | 6.84 |");
        assertThat(rowOf(markdown, "V3")).isEqualTo("| V3 | 2 | 12395 | 13160 | 10.87 | 11.43 |");
    }

    @Test
    void jmhTableShowsScoreAndErrorInTheBenchmarkUnit() throws IOException, URISyntaxException {
        String markdown =
                OverheadReport.jmhSection(RunResultReaderTest.session().resolve("jmh/results.json"));

        assertThat(markdown)
                .contains("| org.peekaboot.benchmarks.jmh.SpanMapperBenchmark.mapTrace | 1234.57 ± 12.35 | ns/op |")
                .contains("| org.peekaboot.benchmarks.jmh.SpanMapperBenchmark.mapSpan | 87.65 ± NaN | ns/op |");
    }

    @Test
    void writesSummaryCsvAndReportForASession(@TempDir Path out) throws IOException, URISyntaxException {
        OverheadReport.write(RunResultReaderTest.session(), out);

        List<String> csv = Files.readAllLines(out.resolve("summary.csv"));
        assertThat(csv).hasSize(4);
        assertThat(csv.getFirst()).startsWith("variant,rate,repeat,p50Ms,");
        assertThat(csv.get(3)).startsWith("V3,20,2,").endsWith(",false,k6 exit code 99");
        String report = Files.readString(out.resolve("report.md"));
        assertThat(report).contains("## 20 requests per second", "## Startup", "## JMH");
        try (Stream<Path> files = Files.list(out)) {
            assertThat(files.map(path -> path.getFileName().toString()))
                    .containsExactlyInAnyOrder("summary.csv", "report.md");
        }
    }

    @Test
    void aSessionWithoutJmhResultsHasNoJmhSection(@TempDir Path session, @TempDir Path out) throws IOException {
        Files.createDirectories(session.resolve("runs"));
        Files.createDirectories(session.resolve("startup"));

        OverheadReport.write(session, out);

        assertThat(Files.readString(out.resolve("report.md"))).doesNotContain("## JMH");
        assertThat(new ArrayList<>(Files.readAllLines(out.resolve("summary.csv"))))
                .hasSize(1);
    }

    @Test
    void p999HasAColumnMedianAndDelta() {
        List<RunResult> runs = new ArrayList<>();
        threeRepeats("V0", 20, 1).forEach(run -> runs.add(withP999(run, 40)));
        threeRepeats("V3", 20, 1).forEach(run -> runs.add(withP999(run, 46)));
        String markdown = OverheadReport.ratesSection(runs);

        assertThat(markdown).contains("| p99.9 ms |");
        assertThat(rowOf(markdown, "V0")).contains("| 40.00 |");
        assertThat(rowOf(markdown, "V3 - V0")).contains("+6.00 (+15.0%)");
    }

    @Test
    void aMissingP999ShowsADashInsteadOfNaN() {
        List<RunResult> runs = new ArrayList<>(threeRepeats("V0", 20, 1));
        runs.addAll(threeRepeats("V3", 25, 1));
        String markdown = OverheadReport.ratesSection(runs);

        assertThat(markdown).contains("| p99.9 ms |").doesNotContain("NaN");
        assertThat(rowOf(markdown, "V0")).endsWith("| 20.00 | - | 0.00 |");
    }

    @Test
    void aSessionWithoutStartupResultsHasNoStartupSection(@TempDir Path session, @TempDir Path out) throws IOException {
        Files.createDirectories(session.resolve("runs"));

        OverheadReport.write(session, out);

        assertThat(Files.readString(out.resolve("report.md"))).doesNotContain("## Startup");
    }

    @Test
    void aRunAbortedBeforeK6FinishedIsListedAsIncompleteAndLeftOut(@TempDir Path session, @TempDir Path out)
            throws IOException, URISyntaxException {
        copyTree(RunResultReaderTest.session().resolve("runs/V0-20-1"), session.resolve("runs/V0-20-1"));
        Path aborted = Files.createDirectories(session.resolve("runs/V3-20-1"));
        Files.writeString(aborted.resolve("noise"), "62.5\n");

        OverheadReport.write(session, out);

        assertThat(Files.readAllLines(out.resolve("summary.csv"))).hasSize(2);
        assertThat(Files.readString(out.resolve("report.md")))
                .contains("Incomplete runs, left out of every table:\n\n- V3-20-1: no k6-summary.json, ")
                .doesNotContain("| V3 |");
    }

    @Test
    void aRunWithoutItsRecordingIsListedAsIncomplete(@TempDir Path session, @TempDir Path out)
            throws IOException, URISyntaxException {
        copyTree(RunResultReaderTest.session().resolve("runs/V3-20-1"), session.resolve("runs/V3-20-1"));
        Files.delete(session.resolve("runs/V3-20-1/app.jfr"));

        OverheadReport.write(session, out);

        assertThat(Files.readString(out.resolve("report.md"))).contains("- V3-20-1: no app.jfr\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"k6-exit", "app.log"})
    void aRunAbortedBeforeItsValidityCheckIsListedAsIncompleteAndLeftOut(
            String validityInput, @TempDir Path session, @TempDir Path out) throws IOException, URISyntaxException {
        copyTree(RunResultReaderTest.session().resolve("runs/V3-20-1"), session.resolve("runs/V3-20-1"));
        Files.delete(session.resolve("runs/V3-20-1").resolve(validityInput));

        OverheadReport.write(session, out);

        assertThat(Files.readString(out.resolve("report.md")))
                .contains("- V3-20-1: no " + validityInput + "\n")
                .doesNotContain("| V3 |");
    }

    @Test
    void startupIgnoresFilesThatAreNotAStart(@TempDir Path startup) throws IOException, URISyntaxException {
        copyTree(RunResultReaderTest.session().resolve("startup"), startup);
        Files.writeString(startup.resolve(".probe"), "1796524.01\n");

        String markdown = OverheadReport.startupSection(startup);

        assertThat(rowOf(markdown, "V0")).isEqualTo("| V0 | 2 | 8184 | 8309 | 6.78 | 6.84 |");
        assertThat(markdown.lines().filter(line -> line.matches("\\| V\\d .*"))).hasSize(2);
    }

    @Test
    void aCellOfFewerThanThreeValidRepeatsIsMarkedIncompleteInsteadOfJudged() {
        String markdown = OverheadReport.ratesSection(
                List.of(run("V0", 1, 10, 1), run("V0", 2, 30, 1.5), invalid("V0", 3, 20, "k6 exit code 99")));

        assertThat(rowOf(markdown, "V0")).startsWith("| V0 | 2 | ").contains("| 20.00 incomplete |");
        assertThat(spreadRow(markdown, "V0")).isEqualTo("| V0 | 2 | 100.0% incomplete | 40.0% incomplete |");
        assertThat(markdown).doesNotContain("noisy");
    }

    @Test
    void aSpreadOfThreeRepeatsShowsItsCount() {
        String markdown =
                OverheadReport.ratesSection(List.of(run("V0", 1, 95, 1), run("V0", 2, 100, 1), run("V0", 3, 106, 1)));

        assertThat(spreadRow(markdown, "V0")).isEqualTo("| V0 | 3 | 11.0% | 0.0% |");
    }

    @Test
    void comparesTheStarterTheEnabledAndTheSampledVariantWithTheBaselineAndTheEnabledWithOpenTelemetry() {
        List<RunResult> runs = new ArrayList<>(threeRepeats("V0", 20, 1));
        runs.addAll(threeRepeats("V1", 22, 1));
        runs.addAll(threeRepeats("V2", 30, 1));
        runs.addAll(threeRepeats("V3", 25, 1));
        runs.addAll(threeRepeats("V4", 21, 1));

        String markdown = OverheadReport.ratesSection(runs);
        String latency = markdown.substring(0, markdown.indexOf("### Resources"));

        assertThat(latency.lines()
                        .filter(line -> line.matches("\\| V\\d - V\\d .*"))
                        .map(line -> line.substring(0, 11)))
                .containsExactly("| V1 - V0 |", "| V3 - V0 |", "| V4 - V0 |", "| V3 - V2 |");
        assertThat(rowOf(latency, "V1 - V0")).contains("| +2.00 (+10.0%) |");
        assertThat(rowOf(latency, "V3 - V0")).contains("| +5.00 (+25.0%) |");
        assertThat(rowOf(latency, "V4 - V0")).contains("| +1.00 (+5.0%) |");
        assertThat(rowOf(latency, "V3 - V2")).contains("| -5.00 (-16.7%) |");
    }

    @Test
    void aComparisonWithAnIncompleteSideIsMarkedIncomplete() {
        List<RunResult> runs = new ArrayList<>(threeRepeats("V0", 20, 1));
        runs.add(run("V3", 1, 25, 1));

        assertThat(rowOf(OverheadReport.ratesSection(runs), "V3 - V0")).contains("| +5.00 (+25.0%) incomplete |");
    }
}
