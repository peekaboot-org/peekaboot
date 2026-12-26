package org.peekaboot.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.ResultSet;
import java.sql.SQLException;

/** Assertions on JDBC result sets. */
public final class ResultSets {

    private ResultSets() {}

    /** Moves to the next row and fails when there is none. */
    public static void assertHasRow(ResultSet resultSet) throws SQLException {
        // PMD's CheckResultSet rejects next() passed as an argument: https://github.com/pmd/pmd/issues/5209
        boolean hasRow = resultSet.next();
        assertThat(hasRow).isTrue();
    }
}
