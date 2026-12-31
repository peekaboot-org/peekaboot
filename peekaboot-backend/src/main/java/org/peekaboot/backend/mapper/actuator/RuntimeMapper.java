package org.peekaboot.backend.mapper.actuator;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.peekaboot.backend.actuator.parsed.HealthResponse;
import org.peekaboot.backend.actuator.parsed.InfoResponse;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.domain.runtime.MachineInfo;
import org.peekaboot.backend.domain.runtime.MemoryInfo;
import org.peekaboot.backend.domain.runtime.OsInfo;
import org.peekaboot.backend.domain.runtime.ProcessInfo;
import org.peekaboot.backend.domain.runtime.RuntimeInfo;
import org.peekaboot.backend.domain.runtime.StorageInfo;
import org.peekaboot.backend.masking.HostIdentity;

public class RuntimeMapper {

    private final boolean hostDetailsShown;
    private final ReverseDns reverseDns;

    /** The machine's addresses are looked up through {@code reverseDns} only while host details are shown. */
    public RuntimeMapper(boolean hostDetailsShown, ReverseDns reverseDns) {
        this.hostDetailsShown = hostDetailsShown;
        this.reverseDns = reverseDns;
    }

    public RuntimeInfo map(InfoResponse info, HealthResponse health) {
        OsInfo osInfo = extractOsInfo(info);
        MemoryInfo memoryInfo = extractMemoryInfo(info);
        if (!hostDetailsShown) {
            return new RuntimeInfo(
                    osNameOnly(osInfo),
                    memoryInfo,
                    List.of(),
                    null,
                    MachineInfo.current().withoutHostDetails(),
                    true);
        }
        return new RuntimeInfo(
                osInfo,
                memoryInfo,
                extractStorageInfo(health),
                ProcessInfo.current(),
                MachineInfo.current().withNames(reverseDns),
                false);
    }

    private static OsInfo osNameOnly(OsInfo osInfo) {
        return osInfo == null || osInfo.name() == null ? null : new OsInfo(osInfo.name(), null, null);
    }

    private OsInfo extractOsInfo(InfoResponse info) {
        if (info == null || info.os() == null) {
            return null;
        }

        InfoResponse.OsDescriptor os = info.os();
        if (os.name() == null && os.version() == null && os.arch() == null) {
            return null;
        }
        return new OsInfo(os.name(), os.version(), os.arch());
    }

    private MemoryInfo extractMemoryInfo(InfoResponse info) {
        if (info == null || info.process() == null || info.process().memory() == null) {
            return null;
        }

        InfoResponse.ProcessDescriptor.MemoryDescriptor memory = info.process().memory();

        long heapUsed = memory.heap() != null ? zeroIfNull(memory.heap().used()) : 0;
        long heapMax = memory.heap() != null ? zeroIfNull(memory.heap().max()) : 0;
        long nonHeapUsed =
                memory.nonHeap() != null ? zeroIfNull(memory.nonHeap().used()) : 0;

        if (heapUsed == 0 && heapMax == 0) {
            return null;
        }
        return MemoryInfo.of(heapUsed, heapMax, nonHeapUsed);
    }

    private static long zeroIfNull(Long value) {
        return value != null ? value : 0;
    }

    private List<StorageInfo> extractStorageInfo(HealthResponse health) {
        if (health == null) {
            return List.of();
        }

        List<StorageInfo> result = new ArrayList<>();
        HealthResponse.ComponentDescriptor diskSpace = health.components().get(HostIdentity.DISK_SPACE_COMPONENT);

        if (diskSpace != null) {
            Map<String, Object> details = diskSpace.details();
            String path = details.get("path") != null ? details.get("path").toString() : "/";
            long total = getLongValue(details, "total");
            long free = getLongValue(details, "free");
            if (total > 0) {
                result.add(StorageInfo.of(path, total, free));
            }
        }
        return List.copyOf(result);
    }

    private long getLongValue(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number n) {
            return n.longValue();
        }
        return 0;
    }
}
