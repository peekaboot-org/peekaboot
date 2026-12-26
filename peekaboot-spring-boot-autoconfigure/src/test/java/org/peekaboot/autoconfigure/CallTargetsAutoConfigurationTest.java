package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.domain.trace.SpanNode;
import org.peekaboot.backend.domain.trace.call.Attributed;
import org.peekaboot.backend.domain.trace.call.Origin;
import org.peekaboot.backend.domain.trace.call.SqlTarget;
import org.peekaboot.backend.mapper.trace.CallTargets;
import org.peekaboot.backend.service.TraceInsightsService;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;

/**
 * Runs without the health auto-configuration, so without the health connection sources: the data source's
 * name must reach a served trace without them. Each test reads a real served span, not just a bean.
 */
class CallTargetsAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    PeekabootAutoConfiguration.class,
                    PeekabootTracingAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class,
                    PeekabootPathsAutoConfiguration.class))
            .withPropertyValues("peekaboot.enabled=true");

    private static DataSource pool(String poolName) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName(poolName);
        pool.setJdbcUrl("jdbc:h2:mem:" + poolName);
        return pool;
    }

    private static SpanNode servedConnection(AssertableWebApplicationContext context, String pool, String name) {
        return served(context, TraceFixtures.connection(pool, name));
    }

    private static SpanNode served(AssertableWebApplicationContext context, SpanData connection) {
        TraceStore traceStore = context.getBean(TraceStore.class);
        TraceFixtures.addRootSpan(traceStore);
        traceStore.addSpan(connection);
        return context.getBean(TraceInsightsService.class)
                .getTrace(TraceFixtures.TRACE_ID)
                .orElseThrow()
                .data()
                .rootSpan()
                .children()
                .getFirst();
    }

    @Test
    void aPoolsNameLeadsAServedConnectionToItsDataSourceBean() {
        contextRunner
                .withBean("inventory", DataSource.class, () -> pool("inventory-db"))
                .withBean("orders", DataSource.class, () -> pool("orders-db"))
                .run(context -> {
                    assertThat(context).hasSingleBean(CallTargets.class).hasSingleBean(DataSourceMatcher.class);

                    SpanNode connection = servedConnection(context, "orders-db", "orders");

                    assertThat(connection.callType()).isEqualTo(CallType.SQL);
                    assertThat(((SqlTarget) connection.call()).dataSource())
                            .isEqualTo(new Attributed<>("orders", Origin.CONFIGURATION));
                });
    }

    @Test
    void theOnlyDataSourceOfAnApplicationWithoutHikariIsTheMatch() {
        contextRunner
                .withClassLoader(new FilteredClassLoader("com.zaxxer.hikari"))
                .withBean("orders", DataSource.class, JdbcDataSource::new)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(DataSourceMatcher.class);

                    SpanNode connection = served(context, TraceFixtures.unpooledConnection("7f1c"));

                    assertThat(((SqlTarget) connection.call()).dataSource())
                            .isEqualTo(new Attributed<>("orders", Origin.CONFIGURATION));
                });
    }

    @Test
    void anApplicationsOwnCallTargetsBeanWins() {
        contextRunner
                .withBean("orders", DataSource.class, () -> pool("orders-db"))
                .withBean(CallTargets.class, () -> CallTargets.NONE)
                .run(context -> {
                    assertThat(context.getBean(CallTargets.class)).isSameAs(CallTargets.NONE);

                    assertThat(servedConnection(context, "orders-db", "orders").call())
                            .isNull();
                });
    }
}
