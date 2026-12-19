package org.peekaboot.backend.service;

import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.health.HealthCall;
import org.peekaboot.backend.domain.health.HealthHistoryParameters;

/**
 * A health history request, every parameter read and checked.
 *
 * @param window bounds each call by its {@code start}
 * @param cursor the call the previous page ended with; null for the first page
 */
record HealthHistoryQuery(TimeWindow window, int limit, Cursors.@Nullable Issued<Long> cursor) {

    static HealthHistoryQuery of(HealthHistoryParameters parameters) {
        return new HealthHistoryQuery(
                TimeWindow.of(parameters.since(), parameters.until()),
                PageLimit.of(parameters.limit()),
                Cursors.healthCall(parameters.cursor()));
    }

    /** The call the previous page's {@code next} named, by its id; refuses one another numbering handed out. */
    @Nullable
    Long beforeIn(long numbering) {
        return cursor == null ? null : cursor.under(numbering);
    }

    /** {@code before} is the id {@link #beforeIn} answered, null on the first page. */
    boolean admits(HealthCall call, @Nullable Long before) {
        return window.contains(call.start()) && (before == null || call.id() < before);
    }
}
