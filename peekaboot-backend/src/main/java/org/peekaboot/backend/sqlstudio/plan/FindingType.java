package org.peekaboot.backend.sqlstudio.plan;

/** The common problems a plan shows. */
public enum FindingType {
    DISCARDING_SCAN(Severity.WARNING),
    LARGE_SCAN(Severity.NOTE),
    REPEATED_SCAN(Severity.WARNING),
    UNCONDITIONED_JOIN(Severity.WARNING),
    SPILL(Severity.WARNING),
    TEMPORARY_TABLE(Severity.WARNING),
    ESTIMATE_OFF(Severity.WARNING),
    SLOWEST_STEP(Severity.NOTE);

    private final Severity severity;

    FindingType(Severity severity) {
        this.severity = severity;
    }

    /** The usual one. A finding of little weight may be a note all the same. */
    Severity severity() {
        return severity;
    }
}
