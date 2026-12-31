package org.peekaboot.backend.domain.systems;

import java.util.List;
import org.peekaboot.backend.systems.NamedFrom;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKind;

/**
 * A system the app is configured for or called.
 *
 * @param name unique in the run, the name the {@code system} filter of {@code /peekaboot/api/traces} takes
 * @param idle the running app is configured for it, and neither its counters nor its stored traces hold a call to it.
 *     Never for an ended run, whose configuration is unknown, nor for a kind whose calls are not traced
 * @param callsTraced whether spans name calls of this kind at all. False for mail, which Boot does not trace, so
 *     its calls are never counted and an unused mail server cannot be told from a busy one
 * @param topics the topics the app sent messages to, by name
 */
public record OutgoingSystem(
        String name,
        SystemKind kind,
        NamedFrom namedFrom,
        SystemDetails details,
        boolean idle,
        boolean callsTraced,
        List<String> topics,
        Traffic traffic) {

    public OutgoingSystem {
        topics = List.copyOf(topics);
    }
}
