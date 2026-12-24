package org.peekaboot.backend.sqlstudio.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.osslabz.jdbc.DatabaseProduct;
import org.peekaboot.backend.text.SqlLexer;
import org.peekaboot.backend.text.SqlLexer.Token;
import org.peekaboot.backend.text.SqlLexer.TokenType;

/** Tells whether a formatter laid a statement out anew and left the statement itself alone. */
final class LayoutCheck {

    /** Whitespace beside one of these never matters, beside any other symbol it can split or make an operator. */
    private static final String SEPARATORS = "(),;";

    /** Opens a parameter or a variable, so it belongs to the name behind it. */
    private static final String SIGILS = ":@$";

    private LayoutCheck() {}

    /**
     * Whether both texts hold the same literals, names, comments, words and symbols, and two literals in a row share a
     * line in both or in neither. False as well where {@code product} leaves open how either text reads.
     */
    static boolean keeps(String before, String after, DatabaseProduct product) {
        Optional<List<String>> tokens = tokensOf(before, product);
        return tokens.isPresent() && tokens.equals(tokensOf(after, product));
    }

    /** Symbols that stand together are one entry. Empty where a token cannot be read. */
    private static Optional<List<String>> tokensOf(String sql, DatabaseProduct product) {
        SqlLexer lexer = new SqlLexer(sql, product);
        List<String> tokens = new ArrayList<>();
        LiteralGap gap = new LiteralGap();
        boolean open = false;
        int position = 0;
        while (position < sql.length()) {
            if (Character.isWhitespace(sql.charAt(position))) {
                gap.space(sql.charAt(position));
                open = false;
                position++;
                continue;
            }
            Token token = lexer.tokenAt(position);
            if (token.end() == SqlLexer.UNREADABLE) {
                return Optional.empty();
            }
            if (gap.endsWithALineBreak(token.type())) {
                tokens.add("\n");
            }
            String text = sql.substring(position, token.end());
            boolean symbol = isSymbol(token, text);
            if (open && (symbol || SIGILS.indexOf(sql.charAt(position - 1)) >= 0)) {
                tokens.add(tokens.removeLast() + text);
            } else {
                tokens.add(text);
            }
            open = symbol;
            position = token.end();
        }
        return Optional.of(tokens);
    }

    private static boolean isSymbol(Token token, String text) {
        return token.type() == TokenType.TEXT
                && !Character.isLetterOrDigit(text.charAt(0))
                && text.charAt(0) != '_'
                && !SEPARATORS.contains(text);
    }

    /** What stands between two literals: PostgreSQL reads both as one text only where a line ends there. */
    private static final class LiteralGap {

        private boolean afterLiteral;
        private boolean lineBreak;

        void space(char character) {
            lineBreak |= character == '\n' || character == '\r';
        }

        /** Whether a literal starts here on another line than the literal before it. */
        boolean endsWithALineBreak(TokenType next) {
            if (next == TokenType.COMMENT) {
                return false;
            }
            boolean literal = next == TokenType.STRING;
            boolean broken = afterLiteral && literal && lineBreak;
            afterLiteral = literal;
            lineBreak = false;
            return broken;
        }
    }
}
