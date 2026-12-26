package org.peekaboot.backend.domain.trace.call;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** The query is masked, in the order and with the repeats the call carried. */
public record HttpTarget(
        @Nullable Attributed<String> method,
        @Nullable Attributed<String> baseUrl,
        @Nullable Attributed<String> path,
        @Nullable Attributed<List<Parameter>> query)
        implements CallTarget {

    public record Parameter(String name, String value) {}
}
