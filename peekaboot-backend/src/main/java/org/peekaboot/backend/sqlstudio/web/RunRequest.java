package org.peekaboot.backend.sqlstudio.web;

import org.jspecify.annotations.Nullable;

/** {@code id} is the caller's own name for the run, by which it can be cancelled. */
public record RunRequest(
        @Nullable String id,
        @Nullable String dataSource,
        @Nullable Unlogged<String> sql,
        boolean commit) {}
