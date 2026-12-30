package org.peekaboot.backend.systems;

/** A system the app's configuration declares, whether or not any call has reached it. */
public record DeclaredSystem(SystemKey key, SystemDetails details) {}
