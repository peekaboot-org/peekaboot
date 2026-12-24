package org.peekaboot.backend.sqlstudio;

/** What a statement does, as far as a rollback is concerned. */
public enum StatementKind {
    QUERY,
    CHANGE,
    DDL,
    /** Nothing is known about it, so it may not roll back. */
    OTHER;

    static StatementKind of(String keyword) {
        return switch (keyword) {
            case "SELECT", "WITH", "VALUES", "TABLE", "SHOW", "DESCRIBE", "DESC", "EXPLAIN" -> QUERY;
            case "INSERT", "UPDATE", "DELETE", "MERGE", "REPLACE" -> CHANGE;
            case "CREATE", "ALTER", "DROP", "TRUNCATE", "COMMENT", "RENAME" -> DDL;
            default -> OTHER;
        };
    }
}
