package org.peekaboot.backend.domain.trace.call;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** {@code hosts} entries are {@code host:port}, an IPv6 host bracketed, without {@code :port} where none is known. */
public record DataStoreTarget(
        @Nullable Attributed<String> system,
        @Nullable Attributed<List<String>> hosts,
        @Nullable Attributed<Integer> database)
        implements CallTarget {}
