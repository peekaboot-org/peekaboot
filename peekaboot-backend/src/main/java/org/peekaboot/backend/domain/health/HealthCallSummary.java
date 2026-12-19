package org.peekaboot.backend.domain.health;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One row of the health history: a {@link HealthCall} with each check's timing and none of its details.
 *
 * @param checks every leaf component, at any depth, in the report's order; composites are not listed
 */
public record HealthCallSummary(
        long id, Instant start, long durationMs, String status, int httpStatus, boolean timedOut, List<Check> checks) {

    /**
     * One leaf component of the call.
     *
     * @param name the component's path, {@code parent/child} for a nested one
     * @param durationMs {@code null} where Peekaboot did not time the checks
     */
    public record Check(
            String name, String status, @Nullable Long durationMs, boolean timedOut) {}
}
