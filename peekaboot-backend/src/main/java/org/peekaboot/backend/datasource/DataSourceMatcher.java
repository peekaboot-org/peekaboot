package org.peekaboot.backend.datasource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;

/**
 * Finds the DataSource bean a span's data source name belongs to. Never asks a DataSource for a connection.
 *
 * <p>It works over every DataSource bean, not over {@link DataSourceConnections}: that drops a source whose URL is
 * refused or that is no Hikari pool, and a count over what is left would call a second source "single".
 */
public final class DataSourceMatcher {

    private final Map<String, DataSource> dataSources;
    private final Function<DataSource, Optional<String>> poolName;

    public DataSourceMatcher(Map<String, DataSource> dataSources, Function<DataSource, Optional<String>> poolName) {
        this.dataSources = dataSources;
        this.poolName = poolName;
    }

    /** Reads every source's pool name now, so the many spans of one trace are matched against one reading. */
    public Resolved resolve() {
        Map<String, List<String>> beansByTraceName = new HashMap<>();
        String onlyUnnamedBean = null;
        for (Map.Entry<String, DataSource> entry : dataSources.entrySet()) {
            Optional<String> ownName = ownName(entry.getValue());
            if (dataSources.size() == 1 && ownName.isEmpty()) {
                onlyUnnamedBean = entry.getKey();
            }
            beansByTraceName
                    .computeIfAbsent(ownName.orElse(entry.getKey()), name -> new ArrayList<>())
                    .add(entry.getKey());
        }
        return new Resolved(onlyUnnamedBean, beansByTraceName);
    }

    /** The data sources as {@link #resolve()} read them. */
    public static final class Resolved {

        private final @Nullable String onlyUnnamedBean;
        private final Map<String, List<String>> beansByTraceName;

        private Resolved(@Nullable String onlyUnnamedBean, Map<String, List<String>> beansByTraceName) {
            this.onlyUnnamedBean = onlyUnnamedBean;
            this.beansByTraceName = beansByTraceName;
        }

        /**
         * The bean for a name from {@link DbSpans#dataSourceName}. An only source with no pool name of its own is the
         * one whatever the name, since a trace then names it after its database. Otherwise exactly one source must
         * fit: a named pool by its pool name, an unnamed one by its bean name, as a trace names it by that.
         */
        public Optional<String> beanFor(@Nullable String spanDataSourceName) {
            if (onlyUnnamedBean != null) {
                return Optional.of(onlyUnnamedBean);
            }
            List<String> fitting = spanDataSourceName == null
                    ? List.of()
                    : beansByTraceName.getOrDefault(spanDataSourceName, List.of());
            return fitting.size() == 1 ? Optional.of(fitting.getFirst()) : Optional.empty();
        }
    }

    private Optional<String> ownName(DataSource dataSource) {
        return poolName.apply(dataSource).filter(name -> !DbSpans.isGeneratedPoolName(name));
    }
}
