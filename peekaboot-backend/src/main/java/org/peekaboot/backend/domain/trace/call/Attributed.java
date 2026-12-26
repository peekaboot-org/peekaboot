package org.peekaboot.backend.domain.trace.call;

/** A call target's value together with where it came from. */
public record Attributed<T>(T value, Origin origin) {

    public static <T> Attributed<T> fromSpan(T value) {
        return new Attributed<>(value, Origin.SPAN);
    }
}
