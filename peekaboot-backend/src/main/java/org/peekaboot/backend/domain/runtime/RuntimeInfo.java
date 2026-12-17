package org.peekaboot.backend.domain.runtime;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The runtime card's facts. Where {@code peekaboot.insights.host-details.enabled} is false,
 * {@code hostDetailsHidden} is true, {@code process} is null, {@code storage} is empty and
 * {@code os} and {@code machine} keep only what names no host.
 */
public record RuntimeInfo(
        OsInfo os,
        MemoryInfo memory,
        List<StorageInfo> storage,
        @Nullable ProcessInfo process,
        MachineInfo machine,
        boolean hostDetailsHidden) {}
