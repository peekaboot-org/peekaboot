package org.peekaboot.backend.sqlstudio;

/**
 * One statement without its separator.
 *
 * @param keyword its first, in upper case
 * @param changesRows whether it inserts, updates or deletes rows, which a WITH can do and still answer with a SELECT
 */
public record CheckedStatement(String sql, String keyword, StatementKind kind, boolean changesRows) {

    /** Whether it reads rows of its own, unlike a SHOW or an EXPLAIN. */
    public boolean isSelectOrWith() {
        return kind == StatementKind.QUERY && ("SELECT".equals(keyword) || "WITH".equals(keyword));
    }

    /** {@code ddlCommits}: whether the database commits the transaction when it runs DDL. */
    public void requireAllowed(boolean commit, boolean ddlCommits) {
        boolean rollsBack =
                switch (kind) {
                    case QUERY, CHANGE -> true;
                    case DDL -> !ddlCommits;
                    case OTHER -> false;
                };
        if (!commit && !rollsBack) {
            throw new StatementRefusedException(
                    "This " + keyword + " statement may not roll back. Tick \"Commit changes\" to run it.");
        }
    }
}
