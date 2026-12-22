package org.peekaboot.benchmarks.report;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** What the report takes from the JFR recording of a measured window. */
record JfrStatistics(long gcCount, double gcPauseMillis, long allocatedBytes, int maxThreads) {

    private record AllocationSample(Instant time, long bytes) {}

    static JfrStatistics read(Path recording) throws IOException {
        long gcCount = 0;
        double gcPauseMillis = 0;
        int maxThreads = 0;
        Map<Long, List<AllocationSample>> allocationsByThread = new HashMap<>();
        try (RecordingFile file = new RecordingFile(recording)) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                switch (event.getEventType().getName()) {
                    case "jdk.GarbageCollection" -> {
                        gcCount++;
                        gcPauseMillis += event.getDuration("sumOfPauses").toNanos() / 1e6;
                    }
                    case "jdk.JavaThreadStatistics" ->
                        maxThreads = Math.max(maxThreads, (int) event.getLong("activeCount"));
                    case "jdk.ThreadAllocationStatistics" ->
                        allocationsByThread
                                .computeIfAbsent(event.getThread("thread").getJavaThreadId(), id -> new ArrayList<>())
                                .add(new AllocationSample(event.getStartTime(), event.getLong("allocated")));
                    default -> {
                        // not part of the report
                    }
                }
            }
        }
        return new JfrStatistics(gcCount, gcPauseMillis, allocatedBytes(allocationsByThread), maxThreads);
    }

    /**
     * The counters are cumulative per thread and sampled once at the start and once at the end
     * of the recording. A thread first seen after the start was born inside the window, so
     * everything it allocated counts.
     */
    private static long allocatedBytes(Map<Long, List<AllocationSample>> samplesByThread) {
        Instant start = samplesByThread.values().stream()
                .flatMap(List::stream)
                .map(AllocationSample::time)
                .min(Instant::compareTo)
                .orElse(Instant.EPOCH);
        long total = 0;
        for (List<AllocationSample> samples : samplesByThread.values()) {
            samples.sort((a, b) -> a.time().compareTo(b.time()));
            AllocationSample first = samples.getFirst();
            long before = first.time().equals(start) ? first.bytes() : 0;
            total += samples.getLast().bytes() - before;
        }
        return total;
    }
}
