package org.peekaboot.backend.sqlstudio.plan;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/** The databases whose plans can be read. */
public final class PlanReaders {

    private final List<PlanReader> readers;

    /** Where several support a database, the first is used. */
    public PlanReaders(List<PlanReader> readers) {
        this.readers = List.copyOf(readers);
    }

    public Optional<PlanReader> forDatabase(DatabaseMetaData metaData) throws SQLException {
        for (PlanReader reader : readers) {
            if (reader.supports(metaData)) {
                return Optional.of(reader);
            }
        }
        return Optional.empty();
    }
}
