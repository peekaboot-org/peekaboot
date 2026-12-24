package org.peekaboot.backend.sqlstudio.web;

import org.jspecify.annotations.Nullable;

public record CountRequest(
        @Nullable String id,
        @Nullable String dataSource,
        @Nullable Unlogged<String> sql) {}
