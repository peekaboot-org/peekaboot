package org.peekaboot.backend.systems;

/** What a system is, which decides how its calls are read from spans. */
public enum SystemKind {
    SQL,
    DATA_STORE,
    MESSAGING,
    HTTP,
    MAIL
}
