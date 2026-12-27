package org.peekaboot.backend.sqlstudio.web;

import net.osslabz.jdbc.DatabaseProduct;
import org.peekaboot.backend.mapper.trace.SqlFormatter;

/** Lays out SQL Studio's SQL, and leaves alone what the layout would change. */
public final class StudioFormatter {

    private final SqlFormatter formatter;
    private final StudioDataSources dataSources;

    /** {@code formatter} is {@link SqlFormatter#NONE} where the application brings none. */
    public StudioFormatter(SqlFormatter formatter, StudioDataSources dataSources) {
        this.formatter = formatter;
        this.dataSources = dataSources;
    }

    boolean available() {
        return !formatter.equals(SqlFormatter.NONE);
    }

    FormatResponse format(FormatRequest request) {
        String sql = StudioStatements.required("sql", request.sql());
        DatabaseProduct product = dataSources.productOf(request.dataSource());
        try {
            String formatted = formatter.format(sql);
            // Hibernate's formatter breaks lines inside comments and the texts it does not know
            boolean kept = formatted != null && LayoutCheck.keeps(sql, formatted, product);
            return FormatResponse.of(kept ? formatted : null);
        } catch (RuntimeException e) {
            // Hibernate's formatter chokes on some SQL
            return FormatResponse.of(null);
        }
    }
}
