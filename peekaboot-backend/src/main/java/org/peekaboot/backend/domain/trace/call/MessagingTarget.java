package org.peekaboot.backend.domain.trace.call;

import org.jspecify.annotations.Nullable;

public record MessagingTarget(
        @Nullable Attributed<String> destination, @Nullable Attributed<Direction> direction) implements CallTarget {

    public enum Direction {
        SEND,
        RECEIVE
    }
}
