package org.peekaboot.backend.sqlstudio.web;

/** {@code cancelled} is false when nothing ran under the id, or it was past cancelling. */
public record CancelResponse(boolean cancelled) {}
