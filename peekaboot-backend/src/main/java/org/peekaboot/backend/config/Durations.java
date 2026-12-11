package org.peekaboot.backend.config;

import java.time.Duration;

/** Duration checks shared by the settings classes. */
public final class Durations {

    private Durations() {}

    /** Schedules and rings count in milliseconds, so a finer interval cannot be honoured. */
    public static boolean isWholePositiveMillis(Duration interval) {
        return interval != null && interval.toMillis() >= 1 && interval.equals(Duration.ofMillis(interval.toMillis()));
    }
}
