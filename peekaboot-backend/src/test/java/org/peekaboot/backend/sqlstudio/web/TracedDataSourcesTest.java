package org.peekaboot.backend.sqlstudio.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.backend.testsupport.Spans;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;

class TracedDataSourcesTest {

    private final InMemoryTraceStore store = new InMemoryTraceStore(new PeekabootTracingProperties());
    private final Map<String, DataSource> beans = new LinkedHashMap<>();
    private final Map<DataSource, String> poolNames = new HashMap<>();

    private void bean(String name, @Nullable String poolName) {
        DataSource dataSource = new JdbcDataSource();
        beans.put(name, dataSource);
        if (poolName != null) {
            poolNames.put(dataSource, poolName);
        }
    }

    private DataSourceMatcher matcher() {
        return new DataSourceMatcher(beans, dataSource -> Optional.ofNullable(poolNames.get(dataSource)));
    }

    private MatchedDataSource match(String traceId, String spanId) {
        DataSourceMatcher matcher = matcher();
        return new TracedDataSources(() -> store, () -> matcher).match(traceId, spanId);
    }

    private void storeQuery(String traceId, String poolName) {
        store.addSpan(Spans.jdbcQuery("q1", "select 1")
                .in(traceId)
                .tag("jdbc.datasource.pool", poolName)
                .build());
    }

    /** As a restart leaves it: the trace was stored in a run that a later one has ended. */
    private void storeQueryOfAnEarlierRun(String traceId, String poolName) {
        store.beginRun(Instant.parse("2026-12-26T08:00:00Z"));
        storeQuery(traceId, poolName);
        store.beginRun(null);
    }

    @Test
    void anEarlierRunsQueryMatchesThisRunsDataSourceByItsPoolName() {
        bean("dataSource", "orders-db");
        bean("inventory", "inventory-db");
        storeQueryOfAnEarlierRun("t1", "inventory-db");

        assertThat(match("t1", "q1")).isEqualTo(new MatchedDataSource("inventory", true));
    }

    @Test
    void aPoolNameThatFitsNoDataSourceMatchesNone() {
        bean("dataSource", "orders-db");
        storeQueryOfAnEarlierRun("t1", "gone-db");

        assertThat(match("t1", "q1")).isEqualTo(new MatchedDataSource(null, true));
    }

    @Test
    void aPoolNameThatFitsSeveralDataSourcesMatchesNone() {
        bean("a", "shared");
        bean("b", "shared");
        storeQueryOfAnEarlierRun("t1", "shared");

        assertThat(match("t1", "q1")).isEqualTo(new MatchedDataSource(null, true));
    }

    @Test
    void aQueryOfTheRunInProgressMatchesAsItsCallTargetDoes() {
        bean("dataSource", "orders-db");
        bean("inventory", "inventory-db");
        storeQuery("t1", "orders-db");

        assertThat(match("t1", "q1")).isEqualTo(new MatchedDataSource("dataSource", false));
    }

    @Test
    void aTraceOrSpanTheStoreDoesNotHoldIsNotFound() {
        bean("dataSource", "orders-db");
        storeQuery("t1", "orders-db");

        assertNotFound(() -> match("", "q1"));
        assertNotFound(() -> match("t1", ""));
        assertNotFound(() -> match("gone", "q1"));
        assertNotFound(() -> match("t1", "gone"));
        DataSourceMatcher matcher = matcher();
        assertNotFound(() -> new TracedDataSources(() -> null, () -> matcher).match("t1", "q1"));
    }

    /** A lone data source without a pool name fits any name, a connection's pool tag too, but only a query ran SQL. */
    @Test
    void aSpanThatIsNoSqlQueryIsNotFound() {
        bean("dataSource", null);
        store.addSpan(Spans.span("h1").in("t1").build());
        store.addSpan(Spans.jdbcConnection("c1")
                .in("t1")
                .tag("jdbc.datasource.pool", "orders-db")
                .build());

        assertNotFound(() -> match("t1", "h1"));
        assertNotFound(() -> match("t1", "c1"));
    }

    private static void assertNotFound(Runnable match) {
        assertThatThrownBy(match::run)
                .isInstanceOfSatisfying(
                        ApiProblemException.class,
                        refusal -> assertThat(refusal.problem().status()).isEqualTo(404));
    }

    @Test
    void withoutAMatcherNoDataSourceFits() {
        bean("dataSource", "orders-db");
        storeQueryOfAnEarlierRun("t1", "orders-db");

        assertThat(new TracedDataSources(() -> store, () -> null).match("t1", "q1"))
                .isEqualTo(new MatchedDataSource(null, true));
    }
}
