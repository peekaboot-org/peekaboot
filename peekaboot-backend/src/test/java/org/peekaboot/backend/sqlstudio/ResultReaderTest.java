package org.peekaboot.backend.sqlstudio;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.sqlstudio.RunResult.Cell;
import org.peekaboot.backend.sqlstudio.RunResult.Column;

class ResultReaderTest {

    private Connection connection;

    @BeforeEach
    void connect() throws SQLException {
        connection = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID());
    }

    @AfterEach
    void disconnect() throws SQLException {
        connection.close();
    }

    @Test
    void columnsWithTheSameLabelKeepTheirOwnValues() throws SQLException {
        ResultReader.Rows rows = read("select 1 as \"A\", 'x' as \"A\"");

        assertThat(rows.columns()).containsExactly(new Column("A", "INTEGER"), new Column("A", "CHARACTER VARYING"));
        assertThat(rows.rows()).containsExactly(List.of(text("1"), text("x")));
    }

    @Test
    void anEmptyResultKeepsItsColumns() throws SQLException {
        ResultReader.Rows rows = read("select 1 as a where false");

        assertThat(rows.columns()).containsExactly(new Column("A", "INTEGER"));
        assertThat(rows.rows()).isEmpty();
        assertThat(rows.moreRows()).isFalse();
    }

    @ParameterizedTest(name = "{0} rows")
    @CsvSource({"999, 999, false", "1000, 1000, false", "1001, 1000, true"})
    void aThousandRowsAreRead(int available, int read, boolean moreRows) throws SQLException {
        ResultReader.Rows rows = read("select x from system_range(1, " + available + ")");

        assertThat(rows.rows()).hasSize(read);
        assertThat(rows.moreRows()).isEqualTo(moreRows);
        assertThat(rows.cutBySize()).isFalse();
    }

    @Test
    void nullAndEmptyAndTheWordNullDiffer() throws SQLException {
        List<@Nullable Cell> row = onlyRow("select null, '', 'NULL', cast(null as blob), cast(null as clob)");

        assertThat(row).containsExactly(null, text(""), text("NULL"), null, null);
    }

    @Test
    void aNumberPastDoublePrecisionKeepsItsDigits() throws SQLException {
        assertThat(onlyRow("select 9007199254740993")).containsExactly(text("9007199254740993"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"varchar", "clob"})
    void aLongTextIsCut(String type) throws SQLException {
        assertThat(onlyRow("select cast(repeat('a', 10000) as " + type + "), cast(repeat('a', 10001) as " + type + ")"))
                .containsExactly(text("a".repeat(10_000)), new Cell("a".repeat(10_000), true, null));
    }

    @Test
    void aCutNeverLeavesHalfACharacter() throws SQLException {
        assertThat(onlyRow("select repeat('a', 9999) || U&'\\+01F600' || 'b'"))
                .containsExactly(new Cell("a".repeat(9_999), true, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"blob", "varbinary", "binary(3)"})
    void aBinaryValueShowsItsSize(String type) throws SQLException {
        assertThat(onlyRow("select cast(X'000102' as " + type + ")")).containsExactly(new Cell(null, false, 3L));
    }

    @Test
    void aBlobOfADriverWithoutBlobSupportShowsItsSize() throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("select cast(X'000102' as blob)")) {
            assertThat(ResultReader.read(refusingBlobs(result)).rows())
                    .containsExactly(List.of(new Cell(null, false, 3L)));
        }
    }

    @Test
    void readingStopsPastFiveMegabytesOfText() throws SQLException {
        // three bytes a character, so 30,000 bytes a row
        ResultReader.Rows rows = read("select repeat(U&'\\20AC', 10000) from system_range(1, 300)");

        assertThat(rows.rows()).hasSize(175);
        assertThat(rows.cutBySize()).isTrue();
        assertThat(rows.moreRows()).isTrue();
        assertThat(rows.rows().stream()
                        .mapToLong(row -> row.getFirst().text().getBytes(StandardCharsets.UTF_8).length)
                        .sum())
                .isBetween(5L * 1024 * 1024, 5L * 1024 * 1024 + 30_000);
    }

    /** The driver hands a VARBINARY over whole, a BLOB as a handle that knows its length. */
    @ParameterizedTest
    @CsvSource({"varbinary, 50", "blob, 60"})
    void readingStopsPastFiftyMegabytesOfBytes(String type, int read) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("create table files as select cast(repeat('00', 512 * 1024) as binary varying) as f");
        }

        ResultReader.Rows rows = read("select cast(f as " + type + ") from files, system_range(1, 60)");

        assertThat(rows.rows()).hasSize(read);
        assertThat(rows.cutBySize()).isEqualTo(read < 60);
    }

    @Test
    void aResultThatEndsWithTheRowThatPassesTheLimitIsNotCut() throws SQLException {
        ResultReader.Rows rows = read("select repeat(U&'\\20AC', 10000) from system_range(1, 175)");

        assertThat(rows.rows()).hasSize(175);
        assertThat(rows.cutBySize()).isFalse();
        assertThat(rows.moreRows()).isFalse();
    }

    private static Cell text(String text) {
        return new Cell(text, false, null);
    }

    private List<@Nullable Cell> onlyRow(String sql) throws SQLException {
        List<List<@Nullable Cell>> rows = read(sql).rows();
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private ResultReader.Rows read(String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            return ResultReader.read(result);
        }
    }

    /** As SQLite's driver does, which names the type BLOB all the same. */
    private static ResultSet refusingBlobs(ResultSet result) {
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getBlob")) {
                        throw new SQLFeatureNotSupportedException();
                    }
                    try {
                        return method.invoke(result, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
