package org.peekaboot.backend.sqlstudio.web;

import static org.assertj.core.api.Assertions.assertThat;

import net.osslabz.jdbc.DatabaseProduct;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.mapper.trace.HibernateSqlFormatter;

class LayoutCheckTest {

    private final HibernateSqlFormatter formatter = new HibernateSqlFormatter();

    /** Hibernate's formatter breaks the line inside a comment or a text of each. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "UNKNOWN    | /* don't keep */ delete from person where name = 'black and white' /* it's old */",
                "POSTGRESQL | /* don't keep */ delete from person where name = 'black and white' /* it's old */",
                "ORACLE     | select q'[it's a from b and c]' from dual",
                "UNKNOWN    | select q'[it's a from b and c]' from dual",
                "POSTGRESQL | select $\u00fc$a from b and c$\u00fc$",
                "POSTGRESQL | select $$a from b$$",
                "POSTGRESQL | select $t$a from b$t$",
                "UNKNOWN    | select $$a from b$$",
                "H2         | delete from person -- where id = 1 and x = 2",
                "MYSQL      | delete from person # where id = 1 and x = 2"
            })
    void aLayoutThatChangedTheStatementIsRefused(DatabaseProduct product, String sql) {
        String formatted = formatter.format(sql);

        assertThat(formatted.replaceAll("\\s", "")).as("moves whitespace only").isEqualTo(sql.replaceAll("\\s", ""));
        assertThat(LayoutCheck.keeps(sql, formatted, product)).isFalse();
    }

    /** A backslash escapes the quote on some databases only. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"UNKNOWN", "MYSQL", "POSTGRESQL"})
    void aBackslashInALiteralIsRefused(DatabaseProduct product) {
        assertThat(LayoutCheck.keeps("select 'it\\'s from x'", "select\n'it\\'s from x'", product))
                .isFalse();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "UNKNOWN    | select 'a -- b # c' from t where x >= -1 and y <> 2 or z in (select 1 from u)",
                "H2         | select \"a from b\", count(*) from t",
                "POSTGRESQL | select $$text$$, a::text from t where b ->> 'from x' = 'y' and c = :name",
                "MYSQL      | update `a from b` set c = 'x' /* gone */ where d = 1",
                "ORACLE     | select a /* gone */ from t where b = 'it''s from c'"
            })
    void aLayoutThatMovedOnlyWhitespaceIsKept(DatabaseProduct product, String sql) {
        String formatted = formatter.format(sql);

        assertThat(formatted).isNotEqualTo(sql);
        assertThat(LayoutCheck.keeps(sql, formatted, product)).isTrue();
    }

    @Test
    void whitespaceThatMakesAnotherTokenIsAChange() {
        assertThat(LayoutCheck.keeps("a >= b", "a > = b", DatabaseProduct.H2)).isFalse();
        assertThat(LayoutCheck.keeps("a - -1", "a --1", DatabaseProduct.H2)).isFalse();
        assertThat(LayoutCheck.keeps("a = :b", "a = : b", DatabaseProduct.H2)).isFalse();
        assertThat(LayoutCheck.keeps("a b", "ab", DatabaseProduct.H2)).isFalse();
    }

    /** PostgreSQL reads two literals as one text only where a line break is between them, and else refuses them. */
    @Test
    void aLineBreakGainedOrLostBetweenTwoLiteralsIsAChange() {
        assertThat(keepsOnPostgreSql("select 'foo'\n'bar'", "select\n    'foo' 'bar'"))
                .isFalse();
        assertThat(keepsOnPostgreSql("select 'foo' 'bar'", "select 'foo'\r\n'bar'"))
                .isFalse();
        assertThat(keepsOnPostgreSql("select 'foo' -- one\n 'bar'", "select 'foo' -- one\n\n'bar'"))
                .isTrue();
        assertThat(keepsOnPostgreSql("select 'foo'\n'bar'", "select\n'foo'   \n\n  'bar'"))
                .isTrue();
        assertThat(keepsOnPostgreSql("select 'foo', 'bar'", "select 'foo',\n'bar'"))
                .isTrue();
        assertThat(LayoutCheck.keeps(
                        "select 'foo'\n'bar' from t",
                        formatter.format("select 'foo'\n'bar' from t"),
                        DatabaseProduct.POSTGRESQL))
                .isFalse();
    }

    private static boolean keepsOnPostgreSql(String before, String after) {
        return LayoutCheck.keeps(before, after, DatabaseProduct.POSTGRESQL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"select A", "select", "select a b", "select 'a'"})
    void aTokenChangedAddedOrLostIsAChange(String after) {
        assertThat(LayoutCheck.keeps("select a", after, DatabaseProduct.H2)).isFalse();
    }
}
