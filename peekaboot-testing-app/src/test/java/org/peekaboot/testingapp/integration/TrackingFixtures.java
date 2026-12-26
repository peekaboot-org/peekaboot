package org.peekaboot.testingapp.integration;

import java.time.Instant;
import java.util.List;
import org.peekaboot.testingapp.entity.TrackingEvent;
import org.peekaboot.testingapp.repository.TrackingEventRepository;

/** The history of parcel PB-4711-2093 for a test profile, which seeds no data. */
public final class TrackingFixtures {

    public static final String PARCEL = "PB-4711-2093";

    private static final Object SEEDING = new Object();

    private TrackingFixtures() {}

    /**
     * Saves the history unless the database holds it already, since classes sharing one seed it side by side.
     * Newest event first, so only a query that sorts lists them in order.
     */
    public static void seedParcel(TrackingEventRepository events) {
        synchronized (SEEDING) {
            if (!events.findByParcelNumberOrderByHappenedAt(PARCEL).isEmpty()) {
                return;
            }
            events.saveAll(List.of(
                    event("Delivered", "Munich", "2026-12-16T10:41:00Z"),
                    event("Out for delivery", "Munich", "2026-12-16T06:55:00Z"),
                    event("Departed sorting center", "Nuremberg", "2026-12-15T21:30:00Z"),
                    event("Arrived at sorting center", "Nuremberg", "2026-12-15T18:04:00Z"),
                    event("Picked up", "Hamburg", "2026-12-15T09:47:00Z"),
                    event("Label created", "Hamburg", "2026-12-14T15:12:00Z")));
        }
    }

    private static TrackingEvent event(String status, String location, String happenedAt) {
        TrackingEvent event = new TrackingEvent();
        event.setParcelNumber(PARCEL);
        event.setStatus(status);
        event.setLocation(location);
        event.setHappenedAt(Instant.parse(happenedAt));
        return event;
    }
}
