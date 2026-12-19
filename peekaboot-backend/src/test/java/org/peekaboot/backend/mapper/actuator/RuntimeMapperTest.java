package org.peekaboot.backend.mapper.actuator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.actuator.parsed.HealthResponse;
import org.peekaboot.backend.actuator.parsed.InfoResponse;
import org.peekaboot.backend.domain.runtime.MachineInfo;
import org.peekaboot.backend.domain.runtime.OsInfo;
import org.peekaboot.backend.domain.runtime.ProcessInfo;
import org.peekaboot.backend.domain.runtime.RuntimeInfo;

class RuntimeMapperTest {

    private final RuntimeMapper mapper = new RuntimeMapper(true);

    @Test
    void mapExtractsOsInfo() {
        InfoResponse info = new InfoResponse(null, null, new InfoResponse.OsDescriptor("amd64", "Linux", "5.15"), null);
        RuntimeInfo result = mapper.map(info, null);
        assertThat(result.os().name()).isEqualTo("Linux");
        assertThat(result.os().version()).isEqualTo("5.15");
        assertThat(result.os().arch()).isEqualTo("amd64");
    }

    @Test
    void mapExtractsDiskSpaceFromHealth() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "diskSpace",
                        new HealthResponse.ComponentDescriptor(
                                "UP",
                                null,
                                false,
                                Map.of("total", 500_000_000_000L, "free", 200_000_000_000L, "path", "/"),
                                null)));
        RuntimeInfo result = mapper.map(null, health);
        assertThat(result.storage()).hasSize(1);
        assertThat(result.storage().get(0).usedPercent()).isEqualTo(60.0);
    }

    /** The process and machine facts are the JVM's own, so they are there whatever the actuator said. */
    @Test
    void mapHandlesNullInputs() {
        RuntimeInfo result = mapper.map(null, null);
        assertThat(result.os()).isNull();
        assertThat(result.memory()).isNull();
        assertThat(result.storage()).isEmpty();
        assertThat(result.process()).isSameAs(ProcessInfo.current());
        assertThat(result.machine()).isSameAs(MachineInfo.current());
    }

    /** Only facts that name no host survive: the OS name, the memory readings and the machine's size. */
    @Test
    void hidingHostDetailsKeepsOnlyWhatNamesNoHost() {
        InfoResponse info = new InfoResponse(
                null,
                null,
                new InfoResponse.OsDescriptor("amd64", "Linux", "6.1"),
                new InfoResponse.ProcessDescriptor(new InfoResponse.ProcessDescriptor.MemoryDescriptor(
                        new InfoResponse.ProcessDescriptor.MemoryDescriptor.MemoryUsageDescriptor(
                                500_000_000L, 100_000_000L),
                        null)));
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "diskSpace",
                        new HealthResponse.ComponentDescriptor(
                                "UP", null, false, Map.of("total", 1000L, "free", 500L, "path", "/srv/app"), null)));

        RuntimeInfo result = new RuntimeMapper(false).map(info, health);

        assertThat(result.os()).isEqualTo(new OsInfo("Linux", null, null));
        assertThat(result.storage()).isEmpty();
        assertThat(result.process()).isNull();
        MachineInfo current = MachineInfo.current();
        assertThat(result.machine())
                .isEqualTo(new MachineInfo(
                        current.cpuCount(), null, null, current.totalMemory(), current.container(), List.of()));
        assertThat(result.memory()).isEqualTo(mapper.map(info, health).memory());
        assertThat(result.hostDetailsHidden()).isTrue();
    }

    @Test
    void shownHostDetailsAreServedAsToday() {
        RuntimeInfo result = mapper.map(null, null);

        assertThat(result.process()).isEqualTo(ProcessInfo.current());
        assertThat(result.machine()).isEqualTo(MachineInfo.current());
        assertThat(result.hostDetailsHidden()).isFalse();
    }

    /** The dashboard says why the card is short even where the actuator gave nothing to hide. */
    @Test
    void hiddenWithNoInputsStillSaysSo() {
        assertThat(new RuntimeMapper(false).map(null, null).hostDetailsHidden()).isTrue();
    }

    @Test
    void mapExtractsMemoryInfo() {
        InfoResponse info = new InfoResponse(
                null,
                null,
                null,
                new InfoResponse.ProcessDescriptor(new InfoResponse.ProcessDescriptor.MemoryDescriptor(
                        new InfoResponse.ProcessDescriptor.MemoryDescriptor.MemoryUsageDescriptor(
                                500_000_000L, 100_000_000L),
                        new InfoResponse.ProcessDescriptor.MemoryDescriptor.MemoryUsageDescriptor(-1L, 50_000_000L))));
        RuntimeInfo result = mapper.map(info, null);
        assertThat(result.memory()).isNotNull();
        assertThat(result.memory().heapUsed()).isEqualTo(100_000_000L);
        assertThat(result.memory().heapMax()).isEqualTo(500_000_000L);
        assertThat(result.memory().heapUsedPercent()).isEqualTo(20.0);
    }

    @Test
    void mapHandlesMissingOsInfo() {
        InfoResponse info = new InfoResponse(null, null, null, null);
        RuntimeInfo result = mapper.map(info, null);
        assertThat(result.os()).isNull();
    }

    @Test
    void mapUsesFallbackPathForDiskSpace() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "diskSpace",
                        new HealthResponse.ComponentDescriptor(
                                "UP", null, false, Map.of("total", 1000L, "free", 500L), null)));
        RuntimeInfo result = mapper.map(null, health);
        assertThat(result.storage()).hasSize(1);
        assertThat(result.storage().get(0).path()).isEqualTo("/");
    }

    @Test
    void mapReturnsNullMemoryWhenHeapUsedAndMaxAreBothZero() {
        InfoResponse info = new InfoResponse(
                null,
                null,
                null,
                new InfoResponse.ProcessDescriptor(new InfoResponse.ProcessDescriptor.MemoryDescriptor(
                        new InfoResponse.ProcessDescriptor.MemoryDescriptor.MemoryUsageDescriptor(0L, 0L), null)));
        RuntimeInfo result = mapper.map(info, null);
        assertThat(result.memory()).isNull();
    }

    @Test
    void mapSkipsDiskEntryWhenTotalIsZeroOrNegative() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "diskSpace",
                        new HealthResponse.ComponentDescriptor(
                                "UP", null, false, Map.of("total", 0L, "free", 0L, "path", "/"), null)));
        RuntimeInfo result = mapper.map(null, health);
        assertThat(result.storage()).isEmpty();
    }

    @Test
    void mapReturnsNullOsInfoWhenAllFieldsAreNull() {
        InfoResponse info = new InfoResponse(null, null, new InfoResponse.OsDescriptor(null, null, null), null);
        RuntimeInfo result = mapper.map(info, null);
        assertThat(result.os()).isNull();
    }

    /** A JVM without -Xmx reports an unbounded heap as -1; the share is then zero, never negative. */
    @Test
    void mapReportsAnUnboundedHeapAsAZeroShare() {
        InfoResponse info = new InfoResponse(
                null,
                null,
                null,
                new InfoResponse.ProcessDescriptor(new InfoResponse.ProcessDescriptor.MemoryDescriptor(
                        new InfoResponse.ProcessDescriptor.MemoryDescriptor.MemoryUsageDescriptor(-1L, 100_000_000L),
                        null)));
        RuntimeInfo result = mapper.map(info, null);
        assertThat(result.memory().heapMax()).isEqualTo(-1L);
        assertThat(result.memory().heapUsedPercent()).isZero();
    }

    @Test
    void mapReturnsNullMemoryWhenOnlyNonHeapIsKnown() {
        InfoResponse info = new InfoResponse(
                null,
                null,
                null,
                new InfoResponse.ProcessDescriptor(new InfoResponse.ProcessDescriptor.MemoryDescriptor(
                        null,
                        new InfoResponse.ProcessDescriptor.MemoryDescriptor.MemoryUsageDescriptor(-1L, 50_000_000L))));
        RuntimeInfo result = mapper.map(info, null);
        assertThat(result.memory()).isNull();
    }

    /** A custom disk indicator may render its sizes as text; a total that is not a number is no total. */
    @Test
    void mapSkipsDiskEntryWhoseTotalIsNotANumber() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "diskSpace",
                        new HealthResponse.ComponentDescriptor(
                                "UP", null, false, Map.of("total", "500 GB", "free", "200 GB", "path", "/"), null)));
        RuntimeInfo result = mapper.map(null, health);
        assertThat(result.storage()).isEmpty();
    }
}
