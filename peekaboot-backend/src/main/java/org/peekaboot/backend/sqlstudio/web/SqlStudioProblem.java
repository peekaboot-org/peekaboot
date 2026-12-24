package org.peekaboot.backend.sqlstudio.web;

import java.sql.SQLException;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.problem.ApiProblem;
import org.peekaboot.backend.problem.Problem;
import org.peekaboot.backend.sqlstudio.DriverFailure;
import org.springframework.http.HttpStatus;

/**
 * An {@link ApiProblem} with what a client of SQL Studio tells failures apart by.
 *
 * @param detail the driver's own message among others, with the password of a URL it quotes masked
 * @param reason why Peekaboot refused the request, null for any other failure
 * @param sqlState the database's own code, null where it gave none
 * @param vendorCode the database's own number, null unless the database failed the statement
 * @param cancelled whether the user cancelled the statement
 * @param outcomeUnknown whether a change may or may not have been committed
 */
public record SqlStudioProblem(
        String type,
        String title,
        int status,
        String detail,
        @Nullable String reason,
        @Nullable String sqlState,
        @Nullable Integer vendorCode,
        boolean cancelled,
        boolean outcomeUnknown)
        implements Problem {

    /** Tells a refusal by {@link OwnPageOnly} from the application's own 403. */
    static final SqlStudioProblem NOT_FROM_THE_DASHBOARD = of(
            HttpStatus.FORBIDDEN,
            "SQL Studio answers only requests from its own page.",
            "own-page-only",
            null,
            null,
            false,
            false);

    /** The same problem with another line to its detail. */
    SqlStudioProblem adding(String line) {
        return new SqlStudioProblem(
                type, title, status, detail + "\n" + line, reason, sqlState, vendorCode, cancelled, outcomeUnknown);
    }

    static SqlStudioProblem of(HttpStatus status, @Nullable String detail) {
        return of(status, detail, null, null, null, false, false);
    }

    static SqlStudioProblem cancelled(@Nullable String detail) {
        return of(HttpStatus.CONFLICT, detail, null, null, null, true, false);
    }

    static SqlStudioProblem repeated(StatementRepeatedException repeated) {
        return of(HttpStatus.CONFLICT, repeated.getMessage(), null, null, null, false, repeated.outcomeUnknown());
    }

    /** With the codes of {@code cause}, what the driver threw. */
    static SqlStudioProblem outcomeUnknown(@Nullable String detail, @Nullable Throwable cause) {
        SQLException coded = coded(cause);
        return of(
                HttpStatus.INTERNAL_SERVER_ERROR,
                detail,
                null,
                coded == null ? null : coded.getSQLState(),
                coded == null ? null : coded.getErrorCode(),
                false,
                true);
    }

    static SqlStudioProblem failedBy(SQLException failure) {
        SQLException coded = Objects.requireNonNullElse(coded(failure), failure);
        return of(
                HttpStatus.UNPROCESSABLE_CONTENT,
                messagesOf(failure),
                null,
                coded.getSQLState(),
                coded.getErrorCode(),
                false,
                false);
    }

    private static SqlStudioProblem of(
            HttpStatus status,
            @Nullable String detail,
            @Nullable String reason,
            @Nullable String sqlState,
            @Nullable Integer vendorCode,
            boolean cancelled,
            boolean outcomeUnknown) {
        ApiProblem plain = ApiProblem.of(
                status, DriverFailure.masked(Objects.requireNonNullElse(detail, status.getReasonPhrase())));
        return new SqlStudioProblem(
                plain.type(),
                plain.title(),
                plain.status(),
                plain.detail(),
                reason,
                sqlState,
                vendorCode,
                cancelled,
                outcomeUnknown);
    }

    /** The first failure with an SQLSTATE, null where none has one. */
    private static @Nullable SQLException coded(@Nullable Throwable failure) {
        return chain(failure)
                .filter(SQLException.class::isInstance)
                .map(SQLException.class::cast)
                .filter(link -> link.getSQLState() != null)
                .findFirst()
                .orElse(null);
    }

    /** One line for each cause that says something new, because a pool keeps the driver's reason in one. */
    private static String messagesOf(SQLException failure) {
        StringBuilder messages = new StringBuilder();
        chain(failure)
                .map(Throwable::getMessage)
                .filter(Objects::nonNull)
                .filter(message -> !message.isBlank())
                .forEach(message -> {
                    if (messages.indexOf(message) < 0) {
                        messages.append(messages.isEmpty() ? "" : "\n").append(message);
                    }
                });
        return messages.isEmpty() ? failure.toString() : messages.toString();
    }

    /** Bounded, since two causes can name each other. */
    private static Stream<Throwable> chain(@Nullable Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, Throwable::getCause).limit(10);
    }
}
