package org.peekaboot.backend.tracing.query;

import static org.assertj.core.api.Assertions.assertThat;

import net.osslabz.jdbc.DatabaseProduct;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.tracing.event.CapturedText;

class SqlLiteralMaskerTest {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "SELECT * FROM t WHERE a = 'x' AND b = 42 | SELECT * FROM t WHERE a = ? AND b = ?",
                "SELECT 'it''s' | SELECT ?",
                "SELECT E'a\\nb', N'x', X'0F', B'01', U&'d' | SELECT ?, ?, ?, ?, ?",
                "SELECT 0x1F, 1.5e3, .5, -7 | SELECT ?, ?, ?, -?",
                "SELECT co1_0, t2.c3, :name, ? FROM t | SELECT co1_0, t2.c3, :name, ? FROM t",
                "SELECT /* it's /* nested */ 'x' */ 'y' | SELECT /* it's /* nested */ 'x' */ ?",
                "SELECT \"Col\", \"a\"\"b\" FROM t | SELECT \"Col\", \"a\"\"b\" FROM t",
                "SELECT 'unterminated, secret | SELECT ?",
                "SELECT \"unterminated, secret | SELECT ?",
                "SELECT `unterminated, secret | SELECT ?",
                "SELECT $tag$ unterminated, secret | SELECT ?",
                "SELECT 1 /* unterminated, 'secret' | SELECT ? ?",
                "MERGE INTO walk_gap_scratch KEY (id) VALUES (1, 'pk-secret-42') | MERGE INTO walk_gap_scratch KEY (id) VALUES (?, ?)"
            })
    void masksLiterals(String sql, String expected) {
        assertThat(masked(sql)).isEqualTo(expected);
    }

    /** Once a number starts, its whole word runs into the {@code ?}: newer number syntax keeps no tail. */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
            delimiter = '|',
            value = {
                "binary | SELECT 1 FROM t WHERE a = 0b1010 AND b = 'x' | SELECT ? FROM t WHERE a = ? AND b = ?",
                "octal | SELECT 0o777 | SELECT ?",
                "digit separators | SELECT 1_000_000 | SELECT ?",
                "grouped digit separators | SELECT 123_45_6789 | SELECT ?",
                "hex with separators | SELECT 0xFF_FF | SELECT ?",
                "exponent after a trailing dot | SELECT 1.e5 | SELECT ?",
                "signed exponent | SELECT 1E+10 | SELECT ?",
                "money | SELECT $12.50 | SELECT ?",
                "money under a dollar | SELECT $1.50 | SELECT ?",
                "a dollar and a digit | SELECT $1 FROM t | SELECT ? FROM t",
                "money without a whole part | UPDATE t SET price = $.99 WHERE id = 1 | UPDATE t SET price = ? WHERE id = ?",
                "money without whole parts | SELECT $.50, $.99 FROM t | SELECT ?, ? FROM t"
            })
    void aNumberMasksItsWholeWord(String form, String sql, String expected) {
        assertThat(masked(sql)).isEqualTo(expected);
    }

    /** SQL Server reads {@code [it's]} as a name; read as text, the quote would open a literal that ends at the next one. */
    @Test
    void aBracketOutsideSqlServerFailsClosed() {
        assertThat(masked("SELECT [it's], 'secret' FROM t")).isEqualTo("SELECT ?");
    }

    /** MySQL reads {@code --} as a comment only before whitespace; {@code a--'secret'} subtracts a string there. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"MYSQL", "MARIADB", "UNKNOWN"})
    void aDashDashWithoutWhitespaceFailsClosedWhereMySqlMayRead(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT a--'secret'", product).text()).isEqualTo("SELECT a?");
        assertThat(SqlLiteralMasker.mask("SELECT 1 --", product).text()).isEqualTo("SELECT ? --");
    }

    /** Every other product opens a comment at any {@code --}, so a hand-written banner keeps the statement's text. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            mode = EnumSource.Mode.EXCLUDE,
            names = {"MYSQL", "MARIADB", "UNKNOWN"})
    void aDashDashBannerIsACommentOutsideMySql(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("--- seed ---\nSELECT a--'x'\nFROM t WHERE b = 'secret'", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("--- seed ---\nSELECT a--'x'\nFROM t WHERE b = ?", false));
    }

    /** Only PostgreSQL reads {@code E'a\'} as an escape string; SQL Server reads an alias {@code 'a\'} after column E. */
    @ParameterizedTest
    @EnumSource(value = DatabaseProduct.class, mode = EnumSource.Mode.EXCLUDE, names = "POSTGRESQL")
    void anEscapeStringOutsidePostgreSqlFailsClosed(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT E'a\\', 'secret' FROM t", product)
                        .text())
                .isEqualTo("SELECT ?");
    }

    /** PostgreSQL's lexer takes every non-ASCII character into a dollar quote's tag. */
    @ParameterizedTest
    @ValueSource(strings = {"é", "€", "日本"})
    void aDollarTagMayHoldAnyNonAsciiCharacter(String tag) {
        String delimiter = "$" + tag + "$";

        assertThat(masked("SELECT " + delimiter + " it's 'secret' " + delimiter + ", 'x' FROM t"))
                .isEqualTo("SELECT ?, ? FROM t");
    }

    /** MySQL reads {@code $$} as a name, SQLite {@code $a$} as a parameter; neither reads a dollar quote. */
    @ParameterizedTest
    @EnumSource(value = DatabaseProduct.class, mode = EnumSource.Mode.EXCLUDE, names = "POSTGRESQL")
    void aDollarOutsidePostgreSqlFailsClosed(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT * FROM t WHERE a = $a$ OR b = 'x $a$ secret'", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT * FROM t WHERE a = ?", true));
        assertThat(SqlLiteralMasker.mask("SELECT $$ FROM t WHERE a = 'x $$ secret'", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT ?", true));
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            mode = EnumSource.Mode.EXCLUDE,
            names = {"SQLITE", "UNKNOWN"})
    void moneyIsMaskedAsANumber(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT $12.50 FROM t", product).text())
                .isEqualTo("SELECT ? FROM t");
    }

    /** SQLite reads {@code $1(it's)} as one parameter: a sigil, name characters, then anything up to a space or ). */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "$1 | SELECT ?",
                ":a | SELECT ?",
                "@a | SELECT ?",
                ":€ | SELECT ?",
                ":$ | SELECT ?",
                "@::a | SELECT @:?"
            })
    void aSqliteParameterFailsClosed(String parameter, String expected) {
        String sql = "SELECT " + parameter + "(it's) FROM t WHERE a = 'secret'";

        assertThat(SqlLiteralMasker.mask(sql, DatabaseProduct.SQLITE))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(expected, true));
        assertThat(SqlLiteralMasker.mask(sql, DatabaseProduct.UNKNOWN))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(expected, true));
    }

    /** PostgreSQL reads a {@code $} after any non-ASCII character as part of a name, never as a dollar quote. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "SELECT a€$b$ FROM t WHERE c = 'x $b$ secret' | SELECT a€?",
                "SELECT a𝒳$b$ FROM t WHERE c = 'x $b$ secret' | SELECT a𝒳?",
                "SELECT a€$1$b$ FROM t WHERE c = 'x $b$ secret' | SELECT a€?",
                "SELECT aé$b$ FROM t WHERE c = 'x $b$ secret' | SELECT aé$b$ FROM t WHERE c = ?"
            })
    void aDollarAfterANonAsciiCharacterOpensNoDollarQuote(String sql, String expected) {
        assertThat(masked(sql)).isEqualTo(expected);
    }

    /**
     * PostgreSQL reads {@code €1$a$} on as a name, and before 15 {@code 1a$b$} as {@code 1} and the name {@code a$b$},
     * so a {@code $} that touches a number is no dollar quote's opening.
     */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "POSTGRESQL | SELECT 1$a$, 'x $a$, 'secret' FROM t | SELECT ??",
                "POSTGRESQL | SELECT 1.5$a$, 'x $a$, 'secret' FROM t | SELECT ??",
                "POSTGRESQL | SELECT $1$a$, 'x $a$, 'secret' FROM t | SELECT ??",
                "POSTGRESQL | SELECT €1$a$ FROM t WHERE c = 'x $a$ secret' | SELECT €??",
                "POSTGRESQL | SELECT a𝒳1$b$ FROM t WHERE c = 'x $b$ secret' | SELECT a𝒳??",
                "POSTGRESQL | SELECT ٣1$a$ FROM t WHERE c = 'x $a$ secret' | SELECT ??",
                "POSTGRESQL | SELECT €12e5$a$ FROM t WHERE c = 'x $a$ secret' | SELECT €??",
                "POSTGRESQL | SELECT 1a$b$ FROM t WHERE c = 'x $b$ secret' | SELECT ??",
                "POSTGRESQL | SELECT 1_$a$ FROM t WHERE c = 'x $a$ secret' | SELECT ??",
                "POSTGRESQL | SELECT 0x1F$a$ FROM t WHERE c = 'x $a$ secret' | SELECT ??",
                "POSTGRESQL | SELECT $1a$b$ FROM t WHERE c = 'x $b$ secret' | SELECT ??",
                "H2 | SELECT 1$$, 'x $$, 'secret' FROM t | SELECT ??"
            })
    void aDollarRightAfterANumberOpensNoDollarQuote(DatabaseProduct product, String sql, String expected) {
        assertThat(SqlLiteralMasker.mask(sql, product).text()).isEqualTo(expected);
    }

    /** PostgreSQL opens a dollar quote after anything that cannot continue a name. */
    @Test
    void aDollarQuoteOpensAfterASeparator() {
        assertThat(masked("SELECT 1.$a$x$a$, \"v\"$b$it's$b$, ($c$y$c$), 'p'$d$z$d$ FROM t WHERE a = 'secret'"))
                .isEqualTo("SELECT ??, \"v\"?, (?), ?? FROM t WHERE a = ?");
    }

    @Test
    void aNumberRightAfterADollarQuoteIsMasked() {
        assertThat(masked("SELECT $a$x$a$123 FROM t")).isEqualTo("SELECT ?? FROM t");
    }

    /** PostgreSQL reads {@code €E'a\'} as the name {@code €E} and a standard string. */
    @ParameterizedTest
    @ValueSource(strings = {"€", "𝒳"})
    void anEAfterANonAsciiCharacterPrefixesNoEscapeString(String character) {
        assertThat(masked("SELECT " + character + "E'a\\', 'secret' FROM t")).isEqualTo("SELECT " + character + "?");
    }

    /**
     * MySQL and Oracle end a comment at its first {@code *}{@code /}, and H2's nesting is not relied on, so a nested
     * opening reads two ways.
     */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            mode = EnumSource.Mode.EXCLUDE,
            names = {"POSTGRESQL", "SQLSERVER"})
    void aNestedCommentFailsClosedWhereCommentsDoNotNest(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT /* a /* b */ 'secret' */ 'x'", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT ?", true));
        assertThat(SqlLiteralMasker.mask("SELECT /* a */ 'x'", product).text()).isEqualTo("SELECT /* a */ ?");
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"POSTGRESQL", "SQLSERVER"})
    void aNestedCommentStaysWhereCommentsNest(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT /* a /* b */ 'c' */ 'secret'", product)
                        .text())
                .isEqualTo("SELECT /* a /* b */ 'c' */ ?");
    }

    @Test
    void anEmptyStatementOrLiteralMasksAsUsual() {
        assertThat(SqlLiteralMasker.mask("", DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("", false));
        assertThat(masked("SELECT '', \"\" FROM t")).isEqualTo("SELECT ?, \"\" FROM t");
    }

    /** Only the store's cap is masked, so a huge statement costs the query's thread no more than one that fits. */
    @Test
    void aStatementPastTheCapEndsInAPlaceholder() {
        String sql = "SELECT " + "a, ".repeat(CapturedText.MAX_LENGTH / 3) + "'secret' FROM t";

        assertThat(SqlLiteralMasker.mask(sql, DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(sql.substring(0, CapturedText.MAX_LENGTH - 1) + "?", true));
    }

    @Test
    void aStatementCutInsideALiteralEndsInOnePlaceholder() {
        String sql = "SELECT '" + "x".repeat(CapturedText.MAX_LENGTH) + "' FROM t";

        assertThat(SqlLiteralMasker.mask(sql, DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT ?", true));
    }

    @Test
    void aStatementAtTheCapIsMaskedWhole() {
        String head = "SELECT 'secret' FROM t -- ";
        String sql = head + "x".repeat(CapturedText.MAX_LENGTH - head.length());

        assertThat(SqlLiteralMasker.mask(sql, DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(sql.replace("'secret'", "?"), false));
    }

    /** MySQL ends {@code --} at an ASCII space or control character only; a full-width space there starts a name. */
    @ParameterizedTest
    @ValueSource(strings = {"\u3000", "\u2003"})
    void aDashDashBeforeAUnicodeSpaceFailsClosed(String space) {
        assertThat(SqlLiteralMasker.mask("SELECT a--" + space + "'secret' FROM t", DatabaseProduct.MYSQL)
                        .text())
                .isEqualTo("SELECT a?");
        assertThat(SqlLiteralMasker.mask("SELECT a--" + space + "'secret' FROM t", DatabaseProduct.UNKNOWN)
                        .text())
                .isEqualTo("SELECT a?");
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"POSTGRESQL", "H2", "HSQLDB"})
    void aCarriageReturnEndsALineComment(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT 1 -- c\rFROM t WHERE a = 'secret'", product)
                        .text())
                .isEqualTo("SELECT ? -- c\rFROM t WHERE a = ?");
    }

    /** MySQL and SQLite end a line comment at a line feed only, so text after a lone carriage return reads two ways. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            mode = EnumSource.Mode.EXCLUDE,
            names = {"POSTGRESQL", "H2", "HSQLDB"})
    void aLoneCarriageReturnInALineCommentFailsClosedElsewhere(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("--- seed\r it's\nSELECT * FROM t WHERE a = 'secret'", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("?", true));
        assertThat(SqlLiteralMasker.mask("SELECT 1 -- seed\r it's\nFROM t WHERE a = 'secret'", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT ? ?", true));
        assertThat(SqlLiteralMasker.mask("SELECT 1 -- it's\r\nFROM t WHERE a = 'secret'", product)
                        .text())
                .isEqualTo("SELECT ? -- it's\r\nFROM t WHERE a = ?");
    }

    @Test
    void aQuoteInALineCommentStartsNoLiteral() {
        assertThat(masked("SELECT 1 -- it's a comment\nFROM t WHERE a = 'x'"))
                .isEqualTo("SELECT ? -- it's a comment\nFROM t WHERE a = ?");
    }

    @Test
    void aQuoteInABlockCommentStartsNoLiteral() {
        assertThat(masked("SELECT /* it's */ 'secret' FROM t WHERE a = 'x'"))
                .isEqualTo("SELECT /* it's */ ? FROM t WHERE a = ?");
    }

    @Test
    void aQuoteInsideADollarQuoteStaysInside() {
        assertThat(masked("SELECT $$it's$$, $fn$body 'secret'$fn$, 'x'")).isEqualTo("SELECT ?, ?, ?");
    }

    /** MySQL reads {@code \'} as an escaped quote; read as the literal's end, {@code s secret} would leak. */
    @Test
    void aMySqlBackslashEscapeNeverLeaks() {
        assertThat(masked("SELECT 'it\\'s secret' FROM t WHERE a = 'x'")).isEqualTo("SELECT ?");
    }

    /** Standard SQL ends a literal at {@code \'}; read as an escape, the next literal's {@code secret} would leak. */
    @Test
    void aBackslashBeforeAStandardLiteralsEndNeverLeaks() {
        assertThat(masked("SELECT 'C:\\', 'secret' FROM t")).isEqualTo("SELECT ?");
    }

    /** Spring Data writes it behind every LIKE. A {@code ?} there would count as a placeholder. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            mode = EnumSource.Mode.EXCLUDE,
            names = {"MYSQL", "MARIADB", "UNKNOWN"})
    void theBackslashOfAnEscapeClauseStaysAndTheRestIsRead(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask(
                        "SELECT a FROM t WHERE b LIKE ? escape '\\' AND c LIKE 'x%' ESCAPE\t\n '\\' AND d = 'secret'",
                        product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(
                        "SELECT a FROM t WHERE b LIKE ? escape '\\' AND c LIKE ? ESCAPE\t\n '\\' AND d = ?", false));
        assertThat(SqlLiteralMasker.mask("SELECT a FROM t WHERE {fn lcase(b)} LIKE ? {escape '\\'}", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(
                        "SELECT a FROM t WHERE {fn lcase(b)} LIKE ? {escape '\\'}", false));
    }

    /** With or without NO_BACKSLASH_ESCAPES, {@code '\\'} ends at its second quote. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"MYSQL", "MARIADB"})
    void theDoubledBackslashOfAnEscapeClauseStaysOnMySql(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT a FROM t WHERE b LIKE ? Escape '\\\\' AND d = 'secret'", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(
                        "SELECT a FROM t WHERE b LIKE ? Escape '\\\\' AND d = ?", false));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '"',
            value = {
                "UNKNOWN | escape '\\'",
                "UNKNOWN | escape '\\\\'",
                "MYSQL | escape '\\'",
                "MARIADB | escape '\\'",
                "POSTGRESQL | escape '\\\\'",
                "SQLITE | escape '\\\\'",
                "POSTGRESQL | escape '\\''",
                "MYSQL | escape '\\\\''",
                "H2 | escape '\\a'",
                "H2 | escape 'a\\'",
                "MYSQL | escape '\\\\a'",
                "POSTGRESQL | escape + '\\'",
                "POSTGRESQL | escape ('\\'",
                "POSTGRESQL | escape /* x */ '\\'",
                "POSTGRESQL | escape'\\'",
                "POSTGRESQL | escaped '\\'",
                "POSTGRESQL | xescape '\\'",
                "POSTGRESQL | x_escape '\\'",
                "POSTGRESQL | x$escape '\\'",
                "POSTGRESQL | €escape '\\'",
                "POSTGRESQL | 𝒳escape '\\'",
                "POSTGRESQL | escape€ '\\'",
                "POSTGRESQL | escape\u2003'\\'",
                "POSTGRESQL | e\u017Fcape '\\'",
                "POSTGRESQL | :escape '\\'",
                "POSTGRESQL | @escape '\\'",
                "SQLSERVER | [escape] '\\'",
                "MYSQL | `escape` '\\\\'",
                "POSTGRESQL | t.escape '\\'",
                "POSTGRESQL | t. /* x */ escape '\\'",
                "MYSQL | t.escape '\\\\'",
                "POSTGRESQL | '\\'"
            })
    void aBackslashAnywhereElseFailsClosed(DatabaseProduct product, String backslash) {
        SqlLiteralMasker.MaskedSql masked =
                SqlLiteralMasker.mask("SELECT a " + backslash + ", 'pk-secret' FROM t", product);

        assertThat(masked.maskedToTheEnd()).isTrue();
        assertThat(masked.text()).endsWith("?").doesNotContain("\\").doesNotContain("pk-secret");
    }

    @Test
    void aQuotedNameEscapeFailsClosed() {
        assertMaskedToTheEnd("SELECT \"escape\" '\\', 'pk-secret'", "SELECT \"escape\" ", DatabaseProduct.POSTGRESQL);
    }

    /** What the cut took could have shown that the backslash was read wrongly. */
    @Test
    void anEscapeClauseInACutStatementFailsClosed() {
        String sql =
                "SELECT a FROM t WHERE b LIKE ? escape '\\' AND " + "c = 1 OR ".repeat(CapturedText.MAX_LENGTH / 9);

        assertThat(SqlLiteralMasker.mask(sql, DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT a FROM t WHERE b LIKE ? escape ?", true));
    }

    /** Read on, the backslash may not have ended its literal, so the statement is masked from the first one kept. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '"',
            value = {
                "POSTGRESQL | '\\'",
                "H2 | '\\'",
                "MYSQL | '\\\\'",
            })
    void textThatCannotBeReadBehindAnEscapeClauseMasksFromIt(DatabaseProduct product, String backslash) {
        assertThat(SqlLiteralMasker.mask(
                        "SELECT 'x' FROM t WHERE b LIKE ? escape " + backslash + " AND c LIKE ? escape " + backslash
                                + " AND d = 'unterminated, pk-secret",
                        product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT ? FROM t WHERE b LIKE ? escape ?", true));
    }

    /**
     * With {@code standard_conforming_strings} off, PostgreSQL reads {@code \'} as an escaped quote. What it can run
     * that way shows nothing behind the ESCAPE, also where an apostrophe in a comment balances the quotes.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "a like a escape '\\' x' and name = 'pk-secret'",
                "a like a escape '\\' pk-secret'",
                "escape '\\' pk-secret'",
                "a like a escape '\\' x' and name = 'pk-secret' -- it's",
                "a like a escape '\\' x' and name = 'pk-secret' /* it's */",
                "a like a escape '\\' x' and tags[1] = 'pk-secret' -- it's",
                "a like a escape '\\' x' and name = $$pk-secret'$$",
                "a like a escape '\\' x' and name = N'\\'pk-secret'"
            })
    void aBackslashThatEscapesOnPostgreSqlNeverLeaks(String condition) {
        String sql = "select a from t where false and " + condition;
        SqlLiteralMasker.MaskedSql masked = SqlLiteralMasker.mask(sql, DatabaseProduct.POSTGRESQL);

        assertThat(masked)
                .isEqualTo(new SqlLiteralMasker.MaskedSql(sql.substring(0, sql.indexOf("'\\' ")) + "?", true));
    }

    /** What Spring Data and Hibernate write, with the comments and tags that go around it. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "select p1_0.id from person p1_0 where p1_0.last_name like ? escape '\\'",
                "select a from t where b like ? escape '\\' and c like ? escape '\\' order by d fetch first ? rows only",
                "select a from t where b like ? escape '\\' or upper(c) like upper(?) escape '\\' or d like ? escape '\\'",
                "/* it's findByName */ select a from t where b like ? escape '\\' and c in (?,?)",
                "select \"t\".\"a\" from t where t.b like ? escape '\\' and t.c->>? = ? and t.d::text=?",
                "select a from t where b like ? escape '\\' /*action='find',framework='spring'*/"
            })
    void anOrdinaryLikeOnPostgreSqlStaysWhole(String sql) {
        assertThat(SqlLiteralMasker.mask(sql, DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(sql, false));
    }

    /** Read the other way, these look like the start of another string or like a token no dialect agrees on. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "c = 'N'",
                "c = 'E'",
                "c = 'X' and d = 'B'",
                "c in ('A','B')",
                "c = 'size x'",
                "c = 'a[1]'",
                "c = 'x#y'",
                "c = 'https://x'"
            })
    void aLiteralBehindALikeOnPostgreSqlLeavesTheStatementWhole(String condition) {
        String like = "select a from t where b like ? escape '\\' and ";

        assertThat(SqlLiteralMasker.mask(like + condition, DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(like + condition.replaceAll("'[^']*'", "?"), false));
    }

    @Test
    void literalsBetweenTwoLikesOnPostgreSqlAreMasked() {
        assertThat(SqlLiteralMasker.mask(
                        "select a from t where b like 'x%' escape '\\' and c = 'pk-secret' and d like '%y' escape '\\' and e = 5",
                        DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql(
                        "select a from t where b like ? escape '\\' and c = ? and d like ? escape '\\' and e = ?",
                        false));
    }

    /** PostgreSQL's escape string is the one literal where a backslash means the same in every dialect. */
    @Test
    void anEscapeStringReadsItsBackslashEscapes() {
        assertThat(masked("SELECT e'it\\'s', 'x' FROM t")).isEqualTo("SELECT ?, ? FROM t");
    }

    @Test
    void anOracleQuoteFailsClosed() {
        String masked = masked("SELECT q'[it's]' FROM dual");

        assertThat(masked).isEqualTo("SELECT ?").doesNotContain("it's").doesNotContain("s]");
        assertThat(masked("SELECT Nq'{it's}' FROM dual")).isEqualTo("SELECT ?");
    }

    /** A prefix is a whole word: the tail of {@code seq} or {@code IN} prefixes nothing. */
    @Test
    void aPrefixLetterAtAWordsTailIsNoPrefix() {
        assertThat(masked("SELECT seq'x', a IN'y', abq'z'")).isEqualTo("SELECT seq?, a IN?, abq?");
    }

    /** MySQL reads {@code #} as a comment, PostgreSQL as an operator; a quote after it ends a literal in one only. */
    @Test
    void aHashFailsClosed() {
        assertThat(masked("SELECT a # it's\nFROM t WHERE b = 'secret'")).isEqualTo("SELECT a ?");
    }

    /** H2 reads {@code //} as a line comment, other dialects as operators, so a quote after it reads two ways. */
    @Test
    void aDoubleSlashFailsClosed() {
        assertThat(SqlLiteralMasker.mask("SELECT a // it's\nFROM t WHERE b = 'secret'", DatabaseProduct.H2)
                        .text())
                .isEqualTo("SELECT a ?");
    }

    /** MySQL runs the body of {@code /*!} as SQL, so its literals are no comment. */
    @Test
    void aMySqlExecutableCommentFailsClosed() {
        assertThat(masked("SELECT 1 /*!50000 , 'secret' */ FROM t")).isEqualTo("SELECT ? ?");
    }

    /** MariaDB runs the body of {@code /*M!} as SQL, so its literals are no comment. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"MARIADB", "POSTGRESQL"})
    void aMariaDbExecutableCommentMasksTheRest(DatabaseProduct product) {
        assertMaskedToTheEnd("SELECT 1 /*M! , 'pk-secret' */ FROM t", "SELECT ? ", product);
    }

    /** Doubled quotes, or an empty string followed by a string: an unknown product may read the text either way. */
    @ParameterizedTest
    @ValueSource(strings = {"SELECT '''a'pk-secret'''", "SELECT \"\"\"a\"pk-secret\"\"\""})
    void aTripleQuotedStringOnAnUnknownProductMasksTheRest(String sql) {
        assertMaskedToTheEnd(sql, "SELECT ", DatabaseProduct.UNKNOWN);
    }

    @Test
    void aTripleQuoteOnAKnownProductReadsAsDoubledQuotes() {
        assertThat(SqlLiteralMasker.mask("SELECT '''x' FROM t", DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT ? FROM t", false));
    }

    /** Only MySQL, MariaDB and SQLite read a backtick as a name quote; elsewhere the text reads two ways. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"POSTGRESQL", "UNKNOWN"})
    void aBacktickWhereTheProductReadsNoNameQuoteMasksTheRest(DatabaseProduct product) {
        assertMaskedToTheEnd("SELECT `a', 'pk-secret' ` FROM t", "SELECT ", product);
    }

    @Test
    void aQuoteInsideABacktickNameStaysInTheName() {
        assertThat(SqlLiteralMasker.mask("SELECT `it's`, 'secret' FROM t", DatabaseProduct.MYSQL)
                        .text())
                .isEqualTo("SELECT `it's`, ? FROM t");
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"MYSQL", "MARIADB", "SQLITE"})
    void aBacktickNameStaysAName(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT `name` FROM t WHERE x = 'pk-secret'", product))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT `name` FROM t WHERE x = ?", false));
    }

    @Test
    void doubleQuotesAreLiteralsOnMySql() {
        assertThat(SqlLiteralMasker.mask("SELECT \"secret\", \"a\"\"b\", `c` FROM t", DatabaseProduct.MYSQL)
                        .text())
                .isEqualTo("SELECT ?, ?, `c` FROM t");
    }

    @Test
    void aBackslashInADoubleQuotedMySqlLiteralFailsClosed() {
        assertThat(SqlLiteralMasker.mask("SELECT \"it\\\"s\", \"secret\" FROM t", DatabaseProduct.MYSQL)
                        .text())
                .isEqualTo("SELECT ?");
    }

    @Test
    void aBracketNameOnSqlServerStaysAsWritten() {
        assertThat(SqlLiteralMasker.mask("SELECT [it's], [a]]b], 'secret' FROM t", DatabaseProduct.SQLSERVER)
                        .text())
                .isEqualTo("SELECT [it's], [a]]b], ? FROM t");
        assertThat(SqlLiteralMasker.mask("SELECT [unterminated, 'secret'", DatabaseProduct.SQLSERVER)
                        .text())
                .isEqualTo("SELECT ?");
    }

    /** A product not known to read {@code "x"} as a name reads it as a string, so MySQL behind any URL leaks nothing. */
    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"MYSQL", "MARIADB", "SQLITE", "UNKNOWN"})
    void doubleQuotesAreLiteralsUnlessTheProductReadsThemAsNames(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT \"secret\" FROM t", product).text())
                .isEqualTo("SELECT ? FROM t");
    }

    @ParameterizedTest
    @EnumSource(
            value = DatabaseProduct.class,
            names = {"POSTGRESQL", "ORACLE", "SQLSERVER", "H2", "HSQLDB", "DERBY"})
    void doubleQuotesAreNamesWhereTheProductReadsThemSo(DatabaseProduct product) {
        assertThat(SqlLiteralMasker.mask("SELECT \"Name\" FROM t", product).text())
                .isEqualTo("SELECT \"Name\" FROM t");
    }

    @Test
    void itSaysWhenItMaskedToTheEnd() {
        assertThat(SqlLiteralMasker.mask("SELECT a FROM t WHERE b = 'x", DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT a FROM t WHERE b = ?", true));
        assertThat(SqlLiteralMasker.mask("SELECT a FROM t WHERE b = 'x'", DatabaseProduct.POSTGRESQL))
                .isEqualTo(new SqlLiteralMasker.MaskedSql("SELECT a FROM t WHERE b = ?", false));
    }

    @Test
    void theFirstKeywordSkipsWhitespaceAndComments() {
        assertThat(SqlLiteralMasker.firstKeyword(
                        "  -- note\n /* a /* b */ */\tmerge INTO t", DatabaseProduct.POSTGRESQL))
                .isEqualTo("MERGE");
        assertThat(SqlLiteralMasker.firstKeyword("TRUNCATE TABLE t RESTART IDENTITY", DatabaseProduct.POSTGRESQL))
                .isEqualTo("TRUNCATE");
        assertThat(SqlLiteralMasker.firstKeyword(
                        "/* a like ? escape '\\' */ update t set b = ? where c like ? escape '\\'",
                        DatabaseProduct.POSTGRESQL))
                .isEqualTo("UPDATE");
    }

    @Test
    void firstKeywordReadsAJdbcEscapedCall() {
        assertThat(SqlLiteralMasker.firstKeyword("{call p(?)}", DatabaseProduct.MYSQL))
                .isEqualTo("CALL");
    }

    @Test
    void aStatementThatOpensWithNoWordHasNoFirstKeyword() {
        assertThat(SqlLiteralMasker.firstKeyword("(SELECT 1) UNION (SELECT 2)", DatabaseProduct.POSTGRESQL))
                .isNull();
        assertThat(SqlLiteralMasker.firstKeyword("?", DatabaseProduct.POSTGRESQL))
                .isNull();
        assertThat(SqlLiteralMasker.firstKeyword("  -- only a comment", DatabaseProduct.POSTGRESQL))
                .isNull();
        assertThat(SqlLiteralMasker.firstKeyword("", DatabaseProduct.POSTGRESQL))
                .isNull();
    }

    @Test
    void aLineCommentThatReadsTwoWaysHidesTheFirstKeyword() {
        assertThat(SqlLiteralMasker.firstKeyword("-- note\rSELECT 1", DatabaseProduct.MYSQL))
                .isNull();
        assertThat(SqlLiteralMasker.firstKeyword("-- note\rSELECT 1", DatabaseProduct.POSTGRESQL))
                .isEqualTo("SELECT");
    }

    private static void assertMaskedToTheEnd(String sql, String keptUpToTheToken, DatabaseProduct product) {
        SqlLiteralMasker.MaskedSql masked = SqlLiteralMasker.mask(sql, product);
        assertThat(masked.maskedToTheEnd()).isTrue();
        assertThat(masked.text()).isEqualTo(keptUpToTheToken + "?").doesNotContain("pk-secret");
    }

    /** PostgreSQL: double quotes are names, brackets are subscripts. */
    private static String masked(String sql) {
        return SqlLiteralMasker.mask(sql, DatabaseProduct.POSTGRESQL).text();
    }
}
