package org.peekaboot.backend.sqlstudio.web;

import java.sql.SQLException;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.sqlstudio.ChangeStayedException;
import org.peekaboot.backend.sqlstudio.OutcomeUnknownException;
import org.peekaboot.backend.sqlstudio.SqlCall;
import org.peekaboot.backend.sqlstudio.StatementCancelledException;
import org.peekaboot.backend.sqlstudio.StatementRefusedException;
import org.peekaboot.backend.sqlstudio.StatementTimedOutException;
import org.peekaboot.backend.sqlstudio.StudioBusyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** What a statement answers with, whether it ran or failed. */
final class SqlStudioAnswer {

    private SqlStudioAnswer() {}

    /**
     * Answers a failure here and leaves none to Spring, which logs the exceptions it resolves, under DevTools at WARN.
     * A driver's message can hold the statement and its data, whatever the type of its exception.
     */
    static ResponseEntity<Unlogged<?>> of(SqlCall<?> call) {
        try {
            return ResponseEntity.ok(new Unlogged<>(call.call()));
        } catch (ApiProblemException e) {
            // about the request's fields, and never quotes the SQL
            throw e;
        } catch (SQLException | RuntimeException e) {
            return problem(problemOf(e));
        }
    }

    private static SqlStudioProblem problemOf(Throwable failure) {
        return switch (failure) {
            case StatementRefusedException refused ->
                SqlStudioProblem.of(HttpStatus.UNPROCESSABLE_CONTENT, refused.getMessage());
            case StudioBusyException busy -> SqlStudioProblem.of(HttpStatus.CONFLICT, busy.getMessage());
            case StatementRepeatedException repeated -> SqlStudioProblem.repeated(repeated);
            case StatementCancelledException cancelled -> SqlStudioProblem.cancelled(cancelled.getMessage());
            case StatementTimedOutException timedOut ->
                SqlStudioProblem.of(HttpStatus.GATEWAY_TIMEOUT, timedOut.getMessage());
            case OutcomeUnknownException unknown ->
                SqlStudioProblem.outcomeUnknown(unknown.getMessage(), unknown.getCause());
            case ChangeStayedException stayed -> problemOf(stayed.getCause()).adding(stayed.getMessage());
            case SQLException failed -> SqlStudioProblem.failedBy(failed);
            default -> SqlStudioProblem.of(HttpStatus.INTERNAL_SERVER_ERROR, failure.toString());
        };
    }

    /** The content type is set here, so Spring writes the problem whatever the request's Accept header asked for. */
    private static ResponseEntity<Unlogged<?>> problem(SqlStudioProblem problem) {
        return ResponseEntity.status(problem.status())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(new Unlogged<>(problem));
    }
}
