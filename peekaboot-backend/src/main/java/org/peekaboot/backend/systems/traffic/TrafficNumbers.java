package org.peekaboot.backend.systems.traffic;

import org.jspecify.annotations.Nullable;

/**
 * The calls of one kind of traffic in a window.
 *
 * @param errors the calls that failed
 * @param p95Ms the 95th percentile duration, null without calls
 */
public record TrafficNumbers(
        long calls, long errors, @Nullable Long p95Ms) {

    /** A kind of traffic without a call. */
    public static final TrafficNumbers NONE = new TrafficNumbers(0, 0, null);
}
