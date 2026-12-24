package org.peekaboot.backend.sqlstudio.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.sqlstudio.OutcomeUnknownException;
import org.springframework.http.HttpStatus;

class SqlStudioProblemTest {

    @Test
    void carriesTheDriversMessageAndCodes() {
        SqlStudioProblem problem =
                SqlStudioProblem.failedBy(new SQLException("ERROR: syntax error\n  Position: 1", "42601", 7));

        assertThat(problem.status()).isEqualTo(422);
        assertThat(problem.detail()).isEqualTo("ERROR: syntax error\n  Position: 1");
        assertThat(problem.sqlState()).isEqualTo("42601");
        assertThat(problem.vendorCode()).isEqualTo(7);
        assertThat(problem.cancelled()).isFalse();
        assertThat(problem.outcomeUnknown()).isFalse();
    }

    /** Hikari says only that no connection came, and keeps the driver's reason as the cause. */
    @Test
    void showsTheReasonAPoolHides() {
        SQLException refused = new SQLException("Connection to localhost:5432 refused.", "08001", 3);
        SqlStudioProblem problem = SqlStudioProblem.failedBy(
                new SQLTransientConnectionException("orders-db - Connection is not available.", null, 0, refused));

        assertThat(problem.detail())
                .isEqualTo("orders-db - Connection is not available.\nConnection to localhost:5432 refused.");
        assertThat(problem.sqlState()).isEqualTo("08001");
        assertThat(problem.vendorCode()).isEqualTo(3);
    }

    @Test
    void saysNothingTwice() {
        SqlStudioProblem problem = SqlStudioProblem.failedBy(new SQLException(
                "Failed to initialize pool: refused", new IllegalStateException("refused", new SQLException(" "))));

        assertThat(problem.detail()).isEqualTo("Failed to initialize pool: refused");
    }

    @Test
    void aFailureWithoutAMessageStillHasADetail() {
        assertThat(SqlStudioProblem.failedBy(new SQLException()).detail()).isEqualTo("java.sql.SQLException");
    }

    @Test
    @Timeout(10)
    void causesThatNameEachOtherEnd() {
        SQLException first = new SQLException("first");
        first.initCause(new IllegalStateException("second", first));

        assertThat(SqlStudioProblem.failedBy(first).detail()).isEqualTo("first\nsecond");
    }

    @Test
    void anUnknownOutcomeKeepsItsWordsAndTheDriversCodes() {
        OutcomeUnknownException lost = new OutcomeUnknownException(new SQLException("connection reset", "08006", 9));

        SqlStudioProblem problem = SqlStudioProblem.outcomeUnknown(lost.getMessage(), lost.getCause());

        assertThat(problem.status()).isEqualTo(500);
        assertThat(problem.outcomeUnknown()).isTrue();
        assertThat(problem.detail())
                .startsWith("The database gave no clear answer")
                .contains("connection reset");
        assertThat(problem.sqlState()).isEqualTo("08006");
        assertThat(problem.vendorCode()).isEqualTo(9);
    }

    @Test
    void anUnknownOutcomeMayHaveNoCodes() {
        SqlStudioProblem problem =
                SqlStudioProblem.outcomeUnknown("unclear", new IllegalStateException("driver broke"));

        assertThat(problem.sqlState()).isNull();
        assertThat(problem.vendorCode()).isNull();
    }

    /** pgjdbc quotes a URL it cannot read, SQL Server's driver and H2 theirs. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Unable to parse URL jdbc:postgresql://db:54x/orders?user=app&password=hush-1&ssl=true",
                "Unable to parse URL jdbc:postgresql://db:54x/orders?user=app&sslpassword=hush-1",
                "Unable to parse URL jdbc:postgresql://app:hush-1@db:54x/orders",
                "The URL jdbc:sqlserver://db:14x;user=app;password=hush-1;encrypt=true is not valid",
                "URL format error; but is \"jdbc:h2:mem:orders;USER=app;PASSWORD=hush-1\" [90046-240]"
            })
    void hidesThePasswordOfAUrlTheDriverQuotes(String message) {
        SQLException refused = new SQLException(message, "08001");

        assertThat(List.of(
                        SqlStudioProblem.failedBy(new SQLException("Failed to initialize pool", refused)),
                        SqlStudioProblem.outcomeUnknown(new OutcomeUnknownException(refused).getMessage(), refused),
                        SqlStudioProblem.of(HttpStatus.INTERNAL_SERVER_ERROR, message)))
                .extracting(SqlStudioProblem::detail)
                .allSatisfy(
                        detail -> assertThat(detail).contains("jdbc:", "******").doesNotContain("hush"));
    }
}
