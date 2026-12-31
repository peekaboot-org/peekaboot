package org.peekaboot.backend.systems.callers;

import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.tracing.event.RequestCompletedEvent;

/**
 * Who called: the address, and the recorded peer it came through where a forwarded chain named it. Without an address
 * the caller is the one "external clients".
 */
public record CallerAddress(
        @Nullable String address, @Nullable String via) {

    /** The caller of requests that name no address, public clients and masked ones alike. */
    public static final CallerAddress EXTERNAL = new CallerAddress(null, null);

    /** Stands for calls past the callers a slot keeps. A real caller never has a via without an address. */
    static final CallerAddress UNTRACKED = new CallerAddress(null, "untracked");

    public static CallerAddress of(RequestCompletedEvent request) {
        if (!request.forwardedFor().isEmpty()) {
            return new CallerAddress(request.forwardedFor().getFirst(), request.peerAddress());
        }
        return request.peerAddress() == null ? EXTERNAL : new CallerAddress(request.peerAddress(), null);
    }
}
