package org.peekaboot.backend.domain.trace;

import org.peekaboot.backend.domain.api.IssueSeverity;

/** One problem on one span. {@link RepeatedQueryIssue} and {@link ConnectionHeldIssue} add the fields their types need; every other type is a {@link SpanIssue}. */
public sealed interface TraceIssue permits SpanIssue, RepeatedQueryIssue, ConnectionHeldIssue {

    IssueType type();

    IssueSeverity severity();

    String spanId();

    long value();

    long threshold();

    IssueUnit unit();

    String message();
}
