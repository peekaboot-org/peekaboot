package org.peekaboot.backend.sqlstudio;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class DriverFailureTest {

    /** A log line that ends with the exception's type, and its SQLSTATE where it has one. */
    static final String NO_MESSAGE = ".*: [\\w.$]+(, SQLSTATE \\w+)?";

    @Test
    void namesTheTypeAndTheSqlStateAlone() {
        SQLException failure = new SQLException("duplicate key: (email)=(ada@example.com)", "23505");

        assertThat(DriverFailure.describe(failure)).isEqualTo("java.sql.SQLException, SQLSTATE 23505");
    }

    @Test
    void namesTheTypeAloneWithoutASqlState() {
        assertThat(DriverFailure.describe(new SQLException("select 'secret'"))).isEqualTo("java.sql.SQLException");
        assertThat(DriverFailure.describe(new AbstractMethodError("abort"))).isEqualTo("java.lang.AbstractMethodError");
    }

    @Test
    void masksThePasswordOfAUrlAndNothingElse() {
        assertThat(DriverFailure.masked("no route to jdbc:postgresql://db/orders?user=app&password=hush-1"))
                .isEqualTo("no route to jdbc:postgresql://db/orders?user=app&password=******");
        assertThat(DriverFailure.masked("division by zero")).isEqualTo("division by zero");
        assertThat(DriverFailure.masked(null)).isNull();
    }
}
