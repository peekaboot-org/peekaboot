package org.peekaboot.backend.sqlstudio.web;

import org.jspecify.annotations.Nullable;

/** {@code sql} is null when it cannot be laid out. */
public record FormatResponse(@Nullable Unlogged<String> sql) {

    static FormatResponse of(@Nullable String formatted) {
        return new FormatResponse(formatted == null ? null : new Unlogged<>(formatted));
    }
}
