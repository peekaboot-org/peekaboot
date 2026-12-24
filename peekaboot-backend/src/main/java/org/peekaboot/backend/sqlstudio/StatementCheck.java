package org.peekaboot.backend.sqlstudio;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.regex.Pattern;
import net.osslabz.jdbc.DatabaseProduct;
import org.peekaboot.backend.text.SqlLexer;
import org.peekaboot.backend.text.SqlLexer.Token;
import org.peekaboot.backend.text.SqlLexer.TokenType;

/**
 * Lets through one statement that leaves the transaction to SQL Studio. Fails closed: text that the dialects read
 * differently is refused where the difference could hide a second statement or the first keyword.
 */
public final class StatementCheck {

    private static final Set<String> TRANSACTION_CONTROL =
            Set.of("COMMIT", "ROLLBACK", "BEGIN", "SAVEPOINT", "SAVE", "RELEASE", "END", "ABORT", "XA");

    /** These control the transaction only when they name it, as {@code SET} does for {@code autocommit}. */
    private static final Set<String> MAY_CONTROL_THE_TRANSACTION = Set.of("SET", "START", "PREPARE");

    /** HSQLDB and SQL Server run {@code insert ... commit} as two statements; an unknown product may be either. */
    private static final Set<DatabaseProduct> SEPARATOR_IS_OPTIONAL =
            EnumSet.of(DatabaseProduct.HSQLDB, DatabaseProduct.SQLSERVER, DatabaseProduct.UNKNOWN);

    /** SQL Server ends a number where a letter follows, so {@code select 1commit} commits. */
    private static final String WORD_START = "\\b(?:\\d\\w*?)?";

    /** {@code ON COMMIT DELETE ROWS} defines a temporary table; {@code SET NOCOUNT ON COMMIT} commits. */
    private static final Pattern HIDDEN_TRANSACTION_CONTROL = Pattern.compile(
            WORD_START
                    + "(?:(?!(?<=\\bON )COMMIT (?:PRESERVE ROWS|DELETE ROWS|DROP)\\b)COMMIT"
                    + "|ROLLBACK|AUTOCOMMIT|IMPLICIT_TRANSACTIONS"
                    + "|(?:BEGIN|SAVE|DISTRIBUTED) TRAN(?:SACTION)?)\\b",
            Pattern.CASE_INSENSITIVE);

    /** {@code COMMENT ON} needs an object and its name, or a join on a table named comment would match. */
    private static final Pattern HIDDEN_DDL = Pattern.compile(
            WORD_START
                    + "(?:CREATE\\b|ALTER\\b|DROP\\b|TRUNCATE TABLE\\b"
                    + "|COMMENT ON (?:TABLE|COLUMN|VIEW|SEQUENCE|ROUTINE|TRIGGER) [\\w?])",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern HIDDEN_STATEMENT_THAT_MAY_COMMIT = Pattern.compile(
            WORD_START
                    + "(?:GRANT|REVOKE|EXEC|EXECUTE|BACKUP DATABASE|PERFORM (?:EXPORT|IMPORT|CHECK)"
                    + "|CHECKPOINT|SHUTDOWN|KILL|DBCC|RECONFIGURE)\\b",
            Pattern.CASE_INSENSITIVE);

    /** The one SET an UPDATE owns, in a MERGE or an upsert too, and MySQL's {@code INSERT INTO t SET}. */
    private static final Pattern SET_CLAUSE =
            Pattern.compile("\\bUPDATE\\b.*?\\bSET\\b|\\bINTO [^\\s(]+ SET\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern SET_STATEMENT = Pattern.compile(WORD_START + "SET \\w", Pattern.CASE_INSENSITIVE);

    /** Not the lock {@code FOR UPDATE}, a column {@code t.update}, MySQL's function INSERT() or a {@code MERGE JOIN}. */
    private static final Pattern CHANGE_IN_A_WITH = Pattern.compile(
            "(?<!\\bFOR |\\bFOR NO KEY |\\.)\\b(?:INSERT|UPDATE|DELETE|MERGE)\\b(?! ?\\(| JOIN\\b)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern EXECUTABLE_COMMENT_OPENING = Pattern.compile("^/\\*M?!\\d*");

    private StatementCheck() {}

    /** The one statement in {@code sql}, or a {@link StatementRefusedException} that says why it may not run. */
    public static CheckedStatement check(String sql, DatabaseProduct product) {
        String text = withoutTrailingSeparators(sql);
        String statement = text.indexOf(';') < 0 ? text : onlyStatement(text, product);
        Set<String> keywords = firstKeywords(statement, product);
        if (keywords.isEmpty()) {
            throw new StatementRefusedException("Enter a statement.");
        }
        keywords.forEach(keyword -> refuseTransactionControl(keyword, statement));
        if (keywords.size() > 1) {
            throw unreadableStart();
        }
        String keyword = keywords.iterator().next();
        StatementKind kind = kindOf(keyword, statement, product);
        boolean changesRows =
                kind == StatementKind.CHANGE || ("WITH".equals(keyword) && holdsAChange(statement, product));
        return new CheckedStatement(statement, keyword, kind, changesRows);
    }

    /** Only for what the answer says, so the product's likely reading will do. */
    private static boolean holdsAChange(String withStatement, DatabaseProduct product) {
        return CHANGE_IN_A_WITH
                .matcher(codeAfterTheFirstWord(withStatement, new SqlLexer(withStatement, product)::likelyTokenAt))
                .find();
    }

    private static String withoutTrailingSeparators(String sql) {
        int end = sql.length();
        while (end > 0 && isBlankOrSeparator(sql.charAt(end - 1))) {
            end--;
        }
        return sql.substring(0, end).strip();
    }

    /** The text up to its first separator, refused when anything but comments and separators follows. */
    private static String onlyStatement(String text, DatabaseProduct product) {
        SqlLexer lexer = new SqlLexer(text, product);
        int separator = -1;
        int position = 0;
        while (position < text.length()) {
            Token token = lexer.tokenAt(position);
            if (token.end() == SqlLexer.UNREADABLE) {
                throw new StatementRefusedException("Databases read this text differently, so Peekaboot cannot tell"
                        + " whether a ';' in it starts a second statement. Remove the ';' to run it.");
            }
            char c = text.charAt(position);
            if (separator < 0 && c == ';') {
                separator = position;
            } else if (separator >= 0 && token.type() != TokenType.COMMENT && !isBlankOrSeparator(c)) {
                throw new StatementRefusedException("SQL Studio runs one statement at a time.");
            }
            position = token.end();
        }
        return separator < 0 ? text : text.substring(0, separator).strip();
    }

    /**
     * The first keyword past comments, parentheses and a JDBC escape's brace, upper-cased; empty when there is only
     * that. A server skips an executable comment that names a newer version, so the keyword inside one counts beside
     * the keyword after it.
     */
    private static Set<String> firstKeywords(String sql, DatabaseProduct product) {
        SqlLexer lexer = new SqlLexer(sql, product);
        Set<String> keywords = new LinkedHashSet<>();
        int position = 0;
        while (position < sql.length()) {
            char c = sql.charAt(position);
            if (SqlLexer.isWordStart(c)) {
                keywords.add(sql.substring(position, lexer.endOfWord(position)).toUpperCase(Locale.ROOT));
                return keywords;
            }
            if (Character.isWhitespace(c) || c == '(' || c == '{') {
                position++;
            } else {
                int end = lexer.endOfComment(position);
                if (end == position || end == SqlLexer.UNREADABLE) {
                    throw unreadableStart();
                }
                if (lexer.opensExecutableComment(position)) {
                    keywords.addAll(firstKeywords(bodyOf(sql.substring(position, end)), product));
                }
                position = end;
            }
        }
        return keywords;
    }

    private static String bodyOf(String executableComment) {
        String body = EXECUTABLE_COMMENT_OPENING.matcher(executableComment).replaceFirst("");
        if (body.contains("--")) {
            // a line comment in the body hides its closing, so the body runs on past it
            throw unreadableStart();
        }
        return body.substring(0, body.length() - "*/".length());
    }

    private static void refuseTransactionControl(String keyword, String statement) {
        String text = statement.toUpperCase(Locale.ROOT);
        boolean namesTheTransaction = text.contains("TRANSACTION") || text.contains("AUTOCOMMIT");
        if (TRANSACTION_CONTROL.contains(keyword)
                || (MAY_CONTROL_THE_TRANSACTION.contains(keyword) && namesTheTransaction)) {
            throw transactionControl();
        }
    }

    private static StatementKind kindOf(String keyword, String statement, DatabaseProduct product) {
        StatementKind kind = StatementKind.of(keyword);
        if (SEPARATOR_IS_OPTIONAL.contains(product)) {
            String code = codeAfterTheFirstWord(statement, new SqlLexer(statement, product)::tokenAt);
            if (HIDDEN_TRANSACTION_CONTROL.matcher(code).find()) {
                throw transactionControl();
            }
            if (HIDDEN_STATEMENT_THAT_MAY_COMMIT.matcher(code).find()
                    || (kind != StatementKind.DDL && hidesDdlOrASet(keyword + code))) {
                return StatementKind.OTHER;
            }
        }
        return kind;
    }

    /** Not asked of DDL, whose clauses use the same words, as {@code ALTER TABLE t DROP COLUMN c} does. */
    private static boolean hidesDdlOrASet(String code) {
        return HIDDEN_DDL.matcher(code).find()
                || SET_STATEMENT
                        .matcher(SET_CLAUSE.matcher(code).replaceAll(""))
                        .find();
    }

    /** Strings and quoted names as {@code ?}, comments blanked; from an unreadable token on, the text as written. */
    private static String codeAfterTheFirstWord(String statement, IntFunction<Token> tokenAt) {
        StringBuilder code = new StringBuilder();
        boolean pastTheFirstWord = false;
        int position = 0;
        while (position < statement.length()) {
            Token token = tokenAt.apply(position);
            if (token.end() == SqlLexer.UNREADABLE) {
                code.append(statement, position, statement.length());
                break;
            }
            if (pastTheFirstWord) {
                code.append(
                        switch (token.type()) {
                            case TEXT, NUMBER -> statement.substring(position, token.end());
                            case STRING, QUOTED_NAME -> "?";
                            case COMMENT -> " ";
                        });
            }
            pastTheFirstWord |= SqlLexer.isWordStart(statement.charAt(position));
            position = token.end();
        }
        return code.toString().replaceAll("\\s+", " ");
    }

    private static boolean isBlankOrSeparator(char c) {
        return Character.isWhitespace(c) || c == ';';
    }

    private static StatementRefusedException transactionControl() {
        return new StatementRefusedException(
                "SQL Studio controls the transaction itself, so a statement that changes it does not run.");
    }

    private static StatementRefusedException unreadableStart() {
        return new StatementRefusedException(
                "Databases read the start of this text differently, so Peekaboot cannot tell which statement it is."
                        + " Start with the statement's keyword.");
    }
}
