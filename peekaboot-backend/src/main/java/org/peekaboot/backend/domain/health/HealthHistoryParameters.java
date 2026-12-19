package org.peekaboot.backend.domain.health;

import org.jspecify.annotations.Nullable;

/**
 * The health history's query parameters as the request sent them, each null where it is absent.
 * {@code HealthHistoryService} reads them, so a bad value is refused in one place.
 */
public record HealthHistoryParameters(
        @Nullable String since,
        @Nullable String until,
        @Nullable String limit,
        @Nullable String cursor) {}
