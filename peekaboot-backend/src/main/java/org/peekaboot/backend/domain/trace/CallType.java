package org.peekaboot.backend.domain.trace;

/**
 * What a span does from the application's point of view. Serialized to the UI as the constant
 * name, declared in legend order. The order says nothing about precedence: when a span fits
 * several types, {@code CallTypes} decides.
 */
public enum CallType {
    INCOMING,
    OUTGOING,
    SQL,
    DATA_STORE,
    MESSAGING,
    BACKGROUND,
    APP_CODE
}
