package org.peekaboot.backend.sqlstudio.web;

import org.jspecify.annotations.Nullable;

/** {@code timings} runs the statement to measure it. */
public record ExplainRequest(
        @Nullable String id,
        @Nullable String dataSource,
        @Nullable Unlogged<String> sql,
        boolean timings) {}
