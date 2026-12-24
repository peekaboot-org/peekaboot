package org.peekaboot.backend.sqlstudio.web;

import org.peekaboot.backend.mapper.trace.SqlFormatter;

/**
 * All that SQL Studio's endpoints work with.
 *
 * @param formatter {@link SqlFormatter#NONE} where the application brings none
 */
public record Studio(
        StudioDataSources dataSources,
        StudioStatements statements,
        SqlFormatter formatter,
        CsrfTokenReader csrfTokens) {}
