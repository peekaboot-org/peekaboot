package org.peekaboot.backend.domain.health;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of the health history, newest first.
 *
 * @param next the cursor for the page after this one; null once every matching call was listed
 */
public record HealthHistoryResponse(
        List<HealthCallSummary> calls, @Nullable String next) {}
