package org.peekaboot.backend.domain.trace;

public enum IssueType {
    SLOW,
    VERY_SLOW,
    SLOW_QUERY,
    REPEATED_QUERY,
    CONNECTION_HELD,
    CLIENT_ERROR,
    VALIDATION_FAILED
}
