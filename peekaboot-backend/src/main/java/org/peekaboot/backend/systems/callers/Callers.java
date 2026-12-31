package org.peekaboot.backend.systems.callers;

import java.util.List;

/**
 * The callers of one window. {@code distinct} counts the callers with an address, {@code listed} shows the busiest,
 * and {@code more} and {@code moreCalls} are the callers left out and their calls, calls past the callers kept
 * included.
 */
public record Callers(int distinct, List<CallerRow> listed, long externalCalls, int more, long moreCalls) {

    public Callers {
        listed = List.copyOf(listed);
    }
}
