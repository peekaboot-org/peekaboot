package org.peekaboot.backend.systems.callers;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One caller address. {@code names} is empty where the address is {@code shared}, still {@code namesPending}, or
 * has none.
 */
public record CallerRow(
        String address, @Nullable String via, List<String> names, boolean shared, boolean namesPending, long calls) {

    public CallerRow {
        names = List.copyOf(names);
    }
}
