package org.peekaboot.backend.sqlstudio.web;

import java.util.List;

/** {@code formatter}: whether the application brings what {@code /format} needs. */
public record DataSourcesResponse(List<StudioDataSource> dataSources, boolean formatter) {}
