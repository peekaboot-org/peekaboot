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

    Bounds times(@Nullable Double factor) {
        return factor == null ? UNKNOWN : new Bounds(atLeast * factor, PlanJson.times(atMost, factor));
    }

    Bounds orLess() {
        return new Bounds(0, atMost);
    }

    boolean known() {
        return atMost != null && atMost == atLeast;
    }
}
