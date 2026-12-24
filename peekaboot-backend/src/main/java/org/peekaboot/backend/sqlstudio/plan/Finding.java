package org.peekaboot.backend.sqlstudio.plan;

/** A problem at one step of a plan: what was seen, and what usually helps. */
public record Finding(FindingType type, Severity severity, int nodeId, String text) {}
