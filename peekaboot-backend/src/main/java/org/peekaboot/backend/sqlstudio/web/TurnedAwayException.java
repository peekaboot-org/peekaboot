package org.peekaboot.backend.sqlstudio.web;

import org.peekaboot.backend.problem.Problem;

/** Ends a request that {@link OwnPageOnly} refuses before SQL Studio's handler runs. */
final class TurnedAwayException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Never serialised: the exception lives for one request. */
    private final transient Problem problem;

    TurnedAwayException(Problem problem) {
        super("SQL Studio turned the request away with status " + problem.status());
        this.problem = problem;
    }

    Problem problem() {
        return problem;
    }
}
