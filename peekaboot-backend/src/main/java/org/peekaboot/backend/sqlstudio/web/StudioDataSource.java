package org.peekaboot.backend.sqlstudio.web;

import net.osslabz.jdbc.DatabaseProduct;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.datasource.PoolState;

/**
 * One of the application's data sources and what SQL Studio can do with it, as far as its JDBC URL tells.
 *
 * @param name the bean's name
 * @param product null when unknown, and everything is then on offer for the database to refuse
 * @param timings whether an explain can run the statement to measure it
 * @param explainsChanges whether an INSERT, UPDATE, DELETE or REPLACE can be explained on a read-only connection
 * @param keepsJvmClock whether the driver sends a time as the clock of the JVM, and false where that is not known
 * @param pool null for another pool than Hikari
 */
public record StudioDataSource(
        String name,
        @Nullable String poolName,
        @Nullable String product,
        Explain explain,
        boolean timings,
        boolean explainsChanges,
        boolean keepsJvmClock,
        @Nullable PoolState pool) {

    /** What an explain answers with. */
    public enum Explain {
        TREE,
        /** The database's own text. */
        RAW,
        NONE
    }

    static StudioDataSource of(
            String name,
            @Nullable String poolName,
            DatabaseProduct product,
            boolean keepsJvmClock,
            @Nullable PoolState pool) {
        Explain explain =
                switch (product) {
                    case POSTGRESQL, MYSQL -> Explain.TREE;
                    case MARIADB, H2, UNKNOWN -> Explain.RAW;
                    case ORACLE, SQLSERVER, HSQLDB, DERBY, SQLITE -> Explain.NONE;
                };
        boolean refusesChanges = product == DatabaseProduct.MYSQL || product == DatabaseProduct.MARIADB;
        return new StudioDataSource(
                name,
                poolName,
                product == DatabaseProduct.UNKNOWN ? null : product.name(),
                explain,
                explain == Explain.TREE || product == DatabaseProduct.UNKNOWN,
                explain != Explain.NONE && !refusesChanges,
                keepsJvmClock,
                pool);
    }
}
