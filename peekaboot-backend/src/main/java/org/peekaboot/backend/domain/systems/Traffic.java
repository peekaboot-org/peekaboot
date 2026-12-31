package org.peekaboot.backend.domain.systems;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The numbers of one row, each with the {@code /peekaboot/api/traces} query that lists the stored traces behind it.
 *
 * @param calls the calls in the window, or in the stored traces of an ended run
 * @param errors the calls that failed
 * @param p95Ms the 95th percentile duration, null without calls
 * @param storedTraces the rows {@code traces} lists: every stored trace of the run that holds such a call, counted
 *     whatever the window
 * @param traces the query parameters that list those rows
 * @param failedTraces the query parameters that list the rows holding a failed one
 */
public record Traffic(
        long calls,
        long errors,
        @Nullable Long p95Ms,
        int storedTraces,
        Map<String, String> traces,
        Map<String, String> failedTraces) {}
