package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import net.ttddyy.observation.tracing.QueryContext;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.query.QueryDatabaseProductObservationFilter;
import org.peekaboot.backend.tracing.query.QueryParameterObservationFilter;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

class QueryParameterAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(QueryParameterAutoConfiguration.class))
            .withPropertyValues("peekaboot.enabled=true", "peekaboot.tracing.bind-parameters.enabled=true");

    /** The database product carries no values, so it stays when bind values are off. */
    @Test
    void recordsNoBindValuesWhenTheSwitchIsOff() {
        contextRunner
                .withPropertyValues("peekaboot.tracing.bind-parameters.enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(QueryParameterObservationFilter.class)
                        .hasSingleBean(QueryDatabaseProductObservationFilter.class));
    }

    /** A detected switch is always in the environment; without it the capture fails closed. */
    @Test
    void recordsNoBindValuesWhenTheSwitchIsUnset() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(QueryParameterAutoConfiguration.class))
                .withPropertyValues("peekaboot.enabled=true")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(QueryParameterObservationFilter.class)
                        .hasSingleBean(QueryDatabaseProductObservationFilter.class));
    }

    @Test
    void registersTheFiltersWithDatasourceMicrometerPresent() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(QueryParameterObservationFilter.class);
            assertThat(context).hasSingleBean(QueryDatabaseProductObservationFilter.class);
        });
    }

    /** A host that excludes the starter's instrumentation has no QueryContext to read. */
    @Test
    void staysAwayWithoutDatasourceMicrometer() {
        contextRunner
                .withClassLoader(new FilteredClassLoader(QueryContext.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context)
                            .doesNotHaveBean(QueryParameterObservationFilter.class)
                            .doesNotHaveBean(QueryDatabaseProductObservationFilter.class);
                });
    }

    @Test
    void staysAwayWhenPeekabootIsDisabled() {
        contextRunner
                .withPropertyValues("peekaboot.enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(QueryParameterObservationFilter.class)
                        .doesNotHaveBean(QueryDatabaseProductObservationFilter.class));
    }

    /** Without tracing there is no store for the tag to reach, and no reason to put values on a span. */
    @Test
    void staysAwayWhenTracingIsDisabled() {
        contextRunner
                .withPropertyValues("peekaboot.tracing.enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(QueryParameterObservationFilter.class)
                        .doesNotHaveBean(QueryDatabaseProductObservationFilter.class));
    }

    /**
     * The trace store the tag would land in is servlet-only; a non-web application (a worker, a
     * batch job) has nowhere for the tag to be read, so it must not put raw bind values on its spans.
     */
    @Test
    void staysAwayOnNonServletApplication() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(QueryParameterAutoConfiguration.class))
                .withPropertyValues("peekaboot.enabled=true", "peekaboot.tracing.bind-parameters.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context)
                            .doesNotHaveBean(QueryParameterObservationFilter.class)
                            .doesNotHaveBean(QueryDatabaseProductObservationFilter.class);
                });
    }

    @Test
    void staysAwayOnReactiveApplication() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(QueryParameterAutoConfiguration.class))
                .withPropertyValues("peekaboot.enabled=true", "peekaboot.tracing.bind-parameters.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context)
                            .doesNotHaveBean(QueryParameterObservationFilter.class)
                            .doesNotHaveBean(QueryDatabaseProductObservationFilter.class);
                });
    }
}
