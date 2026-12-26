package org.peekaboot.backend.domain.trace.call;

/** Where a call target's value came from, so the panel can tell what the span recorded from what was configured. */
public enum Origin {
    SPAN,
    CONFIGURATION
}
