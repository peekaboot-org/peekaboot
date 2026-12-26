package org.peekaboot.backend.sqlstudio.web;

/** All that SQL Studio's endpoints work with. */
public record Studio(
        StudioDataSources dataSources,
        TracedDataSources tracedDataSources,
        StudioStatements statements,
        StudioFormatter formatter,
        CsrfTokenReader csrfTokens) {}
