package org.peekaboot.backend.sqlstudio.web;

import org.jspecify.annotations.Nullable;

/** {@code dataSource} tells how the SQL reads. Without it, what the databases read differently is not formatted. */
public record FormatRequest(
        @Nullable String dataSource, @Nullable Unlogged<String> sql) {}
