package org.peekaboot.backend.domain.systems;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The ways traffic came into the app.
 *
 * @param http the requests the app answered, null where neither the counters nor the stored traces hold one
 * @param brokers the brokers the app consumed messages from, by name
 * @param scheduled the runs of scheduled tasks, null where neither the counters nor the stored traces hold one
 */
public record Incoming(
        @Nullable HttpApiEntry http,
        List<BrokerEntry> brokers,
        @Nullable ScheduledEntry scheduled) {

    public Incoming {
        brokers = List.copyOf(brokers);
    }
}
