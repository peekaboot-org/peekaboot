package org.peekaboot.backend.systems;

import org.jspecify.annotations.Nullable;

/**
 * The system one span called.
 *
 * @param seen what the span itself says about the system
 * @param counted whether the span is a call, as opposed to a span that only references the system
 * @param topic the topic a messaging span sent to or received from
 */
public record SystemCall(
        SystemKey key,
        SystemDetails seen,
        boolean counted,
        boolean failed,
        @Nullable Topic topic) {

    public record Topic(String name, Direction direction) {}

    public enum Direction {
        SEND,
        RECEIVE
    }
}
