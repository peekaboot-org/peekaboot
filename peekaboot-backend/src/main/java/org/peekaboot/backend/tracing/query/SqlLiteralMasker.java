package org.peekaboot.backend.tracing.query;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import net.osslabz.jdbc.DatabaseProduct;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.text.SqlLexer;
import org.peekaboot.backend.text.SqlLexer.Token;
import org.peekaboot.backend.text.SqlLexer.TokenType;
import org.peekaboot.backend.tracing.event.CapturedText;

/**
 * A statement with every literal replaced by {@code ?}: single-quoted strings with their prefix, dollar-quoted
 * strings, numbers with the rest of their word, SQL Server money, and double-quoted tokens unless the product is
 * known to read them as names. Identifiers, keywords, placeholders and comments stay as written, and so does the
 * backslash of {@code escape '\'}, which Spring Data writes behind every LIKE: it is no secret, and a {@code ?} there
 * would count as a placeholder. {@code statement-from-trace.js} reads it by the same rule. Where the text cannot be
 * read to its end, it is masked from the first such backslash on, which may not have ended its literal. On PostgreSQL
 * the same goes for text that is whole with {@code standard_conforming_strings} off, where {@code \'} is an escaped
 * quote. Such a server's text can still show where the server itself refuses it for a string without an end.
 *
 * <p>Fails closed: from the first point where the dialects disagree or the text cannot be read (an unterminated quote,
 * identifier or block comment, Oracle's {@code q'} quoting, a backslash inside any literal but PostgreSQL's {@code E''}
 * string and that escape character, MySQL's {@code #}, {@code /*!} and MariaDB's {@code /*M!}, H2's {@code //}, a
 * {@code $} that is no money outside PostgreSQL or right after a name character on it, a {@code $}, {@code :} or
 * {@code @} before a name character where SQLite may read a parameter, a nested block comment outside PostgreSQL and
 * SQL Server, {@code --} before anything but an ASCII space or control character where MySQL may read it, a lone
 * carriage return in a {@code --} comment where it may not end the line, a {@code [} outside SQL Server, a backtick
 * outside MySQL, MariaDB and SQLite, three quote characters in a row where the product is unknown), everything to the
 * end becomes one {@code ?}. So does the text of a statement longer than {@link CapturedText#MAX_LENGTH}, cut to fit
 * it. {@code SqlNormalizer} is not reused because it keeps an unterminated literal as written.
 */
final class SqlLiteralMasker {

    private static final String PLACEHOLDER = "?";

    private static final Set<TokenType> LITERALS = EnumSet.of(TokenType.STRING, TokenType.NUMBER);

    /** Behind one of these ESCAPE is a column, a parameter or a part of a longer name. */
    private static final String BEFORE_A_NAME = ".:@$";

    private SqlLiteralMasker() {}

    /** {@code product} as the query's JDBC URL names it; an unknown one reads {@code "x"} as a string. */
    static MaskedSql mask(String sql, DatabaseProduct product) {
        if (sql.length() <= CapturedText.MAX_LENGTH) {
            // what casts doubt on a kept escape clause can stand anywhere behind it, so only the whole text tells
            MaskedSql masked = masked(sql, product, true);
            return masked.maskedToTheEnd() || new SqlLexer(sql, product).mayEscapeWithBackslashes()
                    ? masked(sql, product, false)
                    : masked;
        }
        // the placeholder that ends the head keeps the result within the cap Peekaboot stores
        String head = CapturedText.head(sql, CapturedText.MAX_LENGTH - PLACEHOLDER.length());
        MaskedSql masked = masked(head, product, false);
        return masked.maskedToTheEnd() ? masked : new MaskedSql(masked.text() + PLACEHOLDER, true);
    }

    /**
     * The first word after whitespace, comments and a JDBC escape's opening brace, upper-cased; null when the statement opens with anything else.
     * {@code product} decides whether block comments nest.
     */
    static @Nullable String firstKeyword(String sql, DatabaseProduct product) {
        SqlLexer lexer = new SqlLexer(sql, product);
        int position = 0;
        while (position < sql.length()) {
            char c = sql.charAt(position);
            if (SqlLexer.isWordStart(c)) {
                return sql.substring(position, lexer.endOfWord(position)).toUpperCase(Locale.ROOT);
            }
            if (Character.isWhitespace(c) || c == '{') {
                position++;
            } else {
                int end = lexer.endOfComment(position);
                if (end == position || end == SqlLexer.UNREADABLE) {
                    return null;
                }
                position = end;
            }
        }
        return null;
    }

    private static MaskedSql masked(String sql, DatabaseProduct product, boolean keepsEscapes) {
        SqlLexer lexer = new SqlLexer(sql, product);
        StringBuilder masked = new StringBuilder(sql.length());
        int position = 0;
        boolean namesSomething = false;
        while (position < sql.length()) {
            char c = sql.charAt(position);
            int endOfEscape = keepsEscapes && !namesSomething && SqlLexer.isWordStart(c)
                    ? lexer.endOfEscapeClause(position)
                    : position;
            if (endOfEscape > position) {
                masked.append(sql, position, endOfEscape);
                position = endOfEscape;
                continue;
            }
            Token token = lexer.tokenAt(position);
            if (token.end() == SqlLexer.UNREADABLE) {
                return new MaskedSql(masked.append(PLACEHOLDER).toString(), true);
            }
            masked.append(LITERALS.contains(token.type()) ? PLACEHOLDER : sql.substring(position, token.end()));
            if (token.type() != TokenType.COMMENT && !Character.isWhitespace(c)) {
                namesSomething = BEFORE_A_NAME.indexOf(c) >= 0;
            }
            position = token.end();
        }
        return new MaskedSql(masked.toString(), false);
    }

    /** The masked text, and whether it failed closed: everything from some point on became one {@code ?}. */
    record MaskedSql(String text, boolean maskedToTheEnd) {}
}
