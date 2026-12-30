package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.backend.testsupport.Spans.span;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.tracing.Span;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.datasource.DataSourceConnections;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.domain.api.TraceView;
import org.peekaboot.backend.domain.trace.TraceResource;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.testsupport.TraceStores;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.peekaboot.backend.tracing.store.InMemoryTraceStore;

/** What reaches the served trace from a real pool's JDBC URL, which an application may well have put a login in. */
class CallTargetsCredentialsTest {

    private static final String USER = "scott";
    private static final String PASSWORD = "tiger-7731";

    private final InMemoryTraceStore store = TraceStores.withDefaults();

    private String servedTraceOf(String jdbcUrl) throws Exception {
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setPoolName("inventory-db");
            pool.setJdbcUrl(jdbcUrl);
            HikariPoolInfo hikari = new HikariPoolInfo();
            CallTargets targets = new CallTargets(
                    () -> List.of(new DataSourceConnections(
                            Map.of("inventory", pool), hikari::jdbcUrlOf, hikari::poolNameOf)),
                    () -> new DataSourceMatcher(Map.of("inventory", pool), hikari::poolNameOf),
                    () -> 0);
            TraceResources resources = new TraceResources(
                    new MaskingEngine(),
                    SqlFormatter.NONE,
                    new PeekabootTracingProperties(),
                    new StackTraceRules(List.of(), List.of()),
                    targets,
                    SystemCatalogues.NONE);
            store.addSpan(span("root")
                    .in("t1")
                    .named("GET /stock")
                    .kind(Span.Kind.SERVER)
                    .at(0, 100)
                    .order(1)
                    .build());
            store.addSpan(span("connection")
                    .in("t1")
                    .parent("root")
                    .named("connection")
                    .kind(Span.Kind.CLIENT)
                    .at(5, 20)
                    .tags(Map.of(
                            "jdbc.datasource.name", "inventory",
                            "jdbc.datasource.pool", "inventory-db",
                            "jdbc.datasource.driver", "com.mysql.cj.jdbc.Driver"))
                    .order(2)
                    .build());
            TraceResource trace = resources.row(store.getTrace("t1").orElseThrow(), null, TraceView.FULL);
            return PeekabootJson.MAPPER.writeValueAsString(trace);
        }
    }

    @Test
    void aLoginBeforeTheFirstHostIsServedNowhereButItsHostIs() throws Exception {
        String served = servedTraceOf("jdbc:mysql://" + USER + ":" + PASSWORD + "@db.internal:3306/inventory");

        assertThat(served).doesNotContain(USER).doesNotContain(PASSWORD);
        assertThat(served).contains("db.internal:3306");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "jdbc:postgresql://db.internal:5432/inventory?user=" + USER + "&password=" + PASSWORD,
                "jdbc:mysql://db.internal:3306/inventory?sslPassword=" + PASSWORD + "&connectionAttributes=u:" + USER,
                "jdbc:mysql://db.internal:3306,backup:" + PASSWORD + "@db2.internal:3306/inventory",
            })
    void aLoginInAnotherPlaceIsServedNowhere(String jdbcUrl) throws Exception {
        String served = servedTraceOf(jdbcUrl);

        assertThat(served).doesNotContain(USER).doesNotContain(PASSWORD);
    }
}
