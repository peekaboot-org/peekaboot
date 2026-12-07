package org.peekaboot.backend.insights.config;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * How a series derives one value per tick from its meters; serialised as the word the panel file uses.
 * {@code utilization} reads a cumulative time counter as the share of the JVM's processors it used, from 0 to 1.
 */
public enum Stat {
    VALUE,
    RATE,
    AVG,
    MAX,
    UTILIZATION;

    @JsonValue
    public String wireName() {
        return WireNames.of(this);
    }
}
