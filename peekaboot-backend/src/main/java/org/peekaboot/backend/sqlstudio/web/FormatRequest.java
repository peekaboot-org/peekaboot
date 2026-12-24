package org.peekaboot.backend.sqlstudio.web;

import org.jspecify.annotations.Nullable;

public record FormatRequest(@Nullable Unlogged<String> sql) {}
