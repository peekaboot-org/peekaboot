package org.peekaboot.backend.sqlstudio.plan;

import org.jspecify.annotations.Nullable;

/**
 * A number a plan may only tell the limits of.
 *
 * @param atMost null where it may be any number
 */
public record Bounds(double atLeast, @Nullable Double atMost) {

    static final Bounds UNKNOWN = new Bounds(0, null);

    static Bounds exactly(double value) {
        return new Bounds(value, value);
    }

    boolean known() {
        return atMost != null && atMost == atLeast;
    }
}
