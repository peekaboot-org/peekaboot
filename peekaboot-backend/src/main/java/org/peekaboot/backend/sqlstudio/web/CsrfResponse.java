package org.peekaboot.backend.sqlstudio.web;

import org.jspecify.annotations.Nullable;

/** The application's own CSRF token and the header it is read from, both null where the application asks for none. */
public record CsrfResponse(
        @Nullable String headerName, @Nullable Unlogged<String> token) {

    static final CsrfResponse NONE = new CsrfResponse(null, null);
}
