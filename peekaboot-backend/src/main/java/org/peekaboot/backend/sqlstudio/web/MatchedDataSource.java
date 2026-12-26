package org.peekaboot.backend.sqlstudio.web;

import org.jspecify.annotations.Nullable;

/**
 * The data source bean of this run that a traced query's recorded data source name fits.
 *
 * @param dataSource null where none or several fit
 * @param earlierRun the trace is of an earlier run, so the match is against data sources that may have changed since
 */
public record MatchedDataSource(@Nullable String dataSource, boolean earlierRun) {}
