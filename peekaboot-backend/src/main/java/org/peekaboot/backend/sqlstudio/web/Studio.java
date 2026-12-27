package org.peekaboot.backend.sqlstudio.web;

/** All that SQL Studio's endpoints work with. */
public record Studio(
        StudioDataSources dataSources,
        StudioStatements statements,
        StudioFormatter formatter,
        CsrfTokenReader csrfTokens) {}
