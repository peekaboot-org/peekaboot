package org.peekaboot.backend.domain.systems;

import java.util.List;

/**
 * The messages the app consumed from one broker.
 *
 * @param system the broker's name, as the outgoing systems name it
 * @param topics the topics the messages came from, by name
 */
public record BrokerEntry(String system, List<String> topics, Traffic traffic) {

    public BrokerEntry {
        topics = List.copyOf(topics);
    }
}
