package org.peekaboot.benchmarks.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class RunResultReaderTest {

    private static final double TOLERANCE = 1e-9;

    static Path session() throws URISyntaxException {
        return Paths.get(
                RunResultReaderTest.class.getResource("/fixtures/session").toURI());
    }

    @Test
    void readsLatencyFromTheK6Summary() throws IOException, URISyntaxException {
        RunResult run = RunResultReader.read(session().resolve("runs/V0-20-1"));

        assertThat(run.variant()).isEqualTo("V0");
        assertThat(run.rate()).isEqualTo(20);
        assertThat(run.repeat()).isEqualTo(1);
        assertThat(run.p50Ms()).isEqualTo(4.881234);
        assertThat(run.p90Ms()).isEqualTo(12.114019);
        assertThat(run.p99Ms()).isEqualTo(26.878709);
        assertThat(run.errorRate()).isZero();
    }

    @Test
    void readsP999WhenK6ExportedIt() throws IOException, URISyntaxException {
        assertThat(RunResultReader.read(session().resolve("runs/V0-20-1")).p999Ms())
                .isEqualTo(35.123456);
    }

    @Test
    void leavesP999UnsetWhenTheSummaryHasNone() throws IOException, URISyntaxException {
        assertThat(RunResultReader.read(session().resolve("runs/V3-20-2")).p999Ms())
                .isNaN();
    }

    @Test
    void dividesTheCpuSecondsByTheTimeBetweenTheTwoSamples() throws IOException, URISyntaxException {
        RunResult v0 = RunResultReader.read(session().resolve("runs/V0-20-1"));
        RunResult v3 = RunResultReader.read(session().resolve("runs/V3-20-1"));

        assertThat(v0.cpuCores())
                .isCloseTo((31806063 - 25684104) / ((1796524.01 - 1796493.47) * 1e6), within(TOLERANCE));
        assertThat(v3.cpuCores())
                .isCloseTo((47109283 - 38869737) / ((1796604.52 - 1796573.96) * 1e6), within(TOLERANCE));
    }

    @Test
    void readsMemoryAndTheLiveHeapAfterGc() throws IOException, URISyntaxException {
        RunResult run = RunResultReader.read(session().resolve("runs/V0-20-1"));

        assertThat(run.memoryCurrentBytes()).isEqualTo(362668032L);
        assertThat(run.anonBytes()).isEqualTo(356012032L);
        assertThat(run.liveHeapBytes()).isEqualTo(38208L * 1024);
    }

    @Test
    void readsGcAllocationAndThreadsFromTheJfrRecording() throws IOException, URISyntaxException {
        RunResult run = RunResultReader.read(session().resolve("runs/V0-20-1"));

        double windowSeconds = 1796524.01 - 1796493.47;
        assertThat(run.gcCount()).isEqualTo(4);
        assertThat(run.gcPauseMsPerMin()).isCloseTo(39.049771 / (windowSeconds / 60), within(1e-6));
        assertThat(run.allocMbPerSec()).isCloseTo(103927024 / 1e6 / windowSeconds, within(1e-9));
        assertThat(run.maxThreads()).isEqualTo(31);
    }

    @Test
    void aValidRunHasNoInvalidReasons() throws IOException, URISyntaxException {
        RunResult run = RunResultReader.read(session().resolve("runs/V0-20-1"));

        assertThat(run.invalidReasons()).isEmpty();
        assertThat(run.valid()).isTrue();
    }

    @Test
    void anInvalidRunCarriesItsReasons() throws IOException, URISyntaxException {
        RunResult run = RunResultReader.read(session().resolve("runs/V3-20-2"));

        assertThat(run.variant()).isEqualTo("V3");
        assertThat(run.repeat()).isEqualTo(2);
        assertThat(run.invalidReasons()).containsExactly("k6 exit code 99");
        assertThat(run.valid()).isFalse();
    }

    @Test
    void rejectsADirectoryThatIsNotARun() throws URISyntaxException {
        Path notARun = session().resolve("startup");

        assertThatThrownBy(() -> RunResultReader.read(notARun))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("<variant>-<rate>-<repeat>");
    }
}
