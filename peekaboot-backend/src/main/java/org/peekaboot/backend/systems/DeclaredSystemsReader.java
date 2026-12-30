package org.peekaboot.backend.systems;

import java.util.List;

/** Reads the systems the running app is configured for. Never opens a connection to any of them. */
public interface DeclaredSystemsReader {

    List<DeclaredSystem> read();
}
