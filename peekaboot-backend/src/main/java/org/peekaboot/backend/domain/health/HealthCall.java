package org.peekaboot.backend.domain.health;

import java.time.Instant;
import java.util.Map;

/**
 * One call to {@code GET /api/health} as the health history keeps it.
 *
 * @param id increasing in the order the calls finished; a restart starts elsewhere
 * @param start when the call began to build its report
 * @param durationMs from start until the report was built
 * @param status the report's status, {@code UNKNOWN} where building it failed
 * @param httpStatus the code the call answered with, 500 where building the report failed
 * @param timedOut {@code true} where any component at any depth timed out
 * @param components as the report served them, masked; empty where building the report failed
 */
public record HealthCall(
        long id,
        Instant start,
        long durationMs,
        String status,
        int httpStatus,
        boolean timedOut,
        Map<String, HealthReport.Component> components) {}
