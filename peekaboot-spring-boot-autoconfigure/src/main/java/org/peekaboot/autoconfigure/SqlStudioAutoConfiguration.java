package org.peekaboot.autoconfigure;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.lifecycle.ContextEvents;
import org.peekaboot.backend.mapper.trace.SqlFormatter;
import org.peekaboot.backend.sqlstudio.RunningStatements;
import org.peekaboot.backend.sqlstudio.StatementRunner;
import org.peekaboot.backend.sqlstudio.StudioConnections;
import org.peekaboot.backend.sqlstudio.plan.MySqlPlanReader;
import org.peekaboot.backend.sqlstudio.plan.PlanReaders;
import org.peekaboot.backend.sqlstudio.plan.PostgresPlanReader;
import org.peekaboot.backend.sqlstudio.plan.RawPlanReader;
import org.peekaboot.backend.sqlstudio.plan.StatementExplainer;
import org.peekaboot.backend.sqlstudio.web.CsrfTokenReader;
import org.peekaboot.backend.sqlstudio.web.DataSourceMatchController;
import org.peekaboot.backend.sqlstudio.web.OwnPageOnly;
import org.peekaboot.backend.sqlstudio.web.SpringSecurityCsrfTokenReader;
import org.peekaboot.backend.sqlstudio.web.SqlStudioController;
import org.peekaboot.backend.sqlstudio.web.Studio;
import org.peekaboot.backend.sqlstudio.web.StudioDataSources;
import org.peekaboot.backend.sqlstudio.web.StudioFormatter;
import org.peekaboot.backend.sqlstudio.web.StudioStatements;
import org.peekaboot.backend.sqlstudio.web.TracedDataSources;
import org.peekaboot.backend.tracing.store.TraceStore;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationCondition;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.web.servlet.config.annotation.DelegatingWebMvcConfiguration;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * SQL Studio's endpoints, for an application with a DataSource. They exist only where the interceptor that asks the
 * dashboard's access rule does, and where Spring MVC serves the dashboard, which it does not under an application's own
 * {@code WebMvcConfigurationSupport}.
 */
@AutoConfiguration(
        after = PeekabootSecurityAutoConfiguration.class,
        afterName = {
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration"
        })
@ConditionalOnPeekabootServlet
@ConditionalOnBooleanProperty(PeekabootPropertyKeys.SQL_STUDIO_ENABLED)
@ConditionalOnClass(WebMvcConfigurer.class)
@ConditionalOnBean(name = "peekabootDashboardAccessInterceptor", value = DelegatingWebMvcConfiguration.class)
@Conditional(SqlStudioAutoConfiguration.AnyDataSourceCondition.class)
@EnableConfigurationProperties(PeekabootProperties.class)
@Import(HikariPoolInfoConfiguration.class)
public class SqlStudioAutoConfiguration {

    @Bean
    public Studio peekabootSqlStudio(
            StudioDataSources studioDataSources,
            TracedDataSources tracedDataSources,
            StudioStatements studioStatements,
            StudioFormatter studioFormatter,
            ObjectProvider<CsrfTokenReader> csrfTokenReader) {
        return new Studio(
                studioDataSources,
                tracedDataSources,
                studioStatements,
                studioFormatter,
                csrfTokenReader.getIfAvailable(() -> CsrfTokenReader.NONE));
    }

    /**
     * Whether SQL Studio is served. Asked of the bean definitions, since the switch can be on without a DataSource and
     * creating the controller would create the DataSources with it.
     */
    static boolean registered(ListableBeanFactory beanFactory) {
        return beanFactory.getBeanNamesForType(SqlStudioController.class, true, false).length > 0;
    }

    /**
     * Ends the statements before the web server's graceful shutdown waits for them. No bean, because Spring creates a
     * lazy one for the event, and the DataSources with it.
     */
    private record ShutdownListener(ApplicationContext ownContext, StudioStatements statements)
            implements ApplicationListener<ContextClosedEvent> {

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            if (ContextEvents.fromOwnContext(event, ownContext)) {
                statements.shutDown();
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class EndpointConfiguration {

        @Bean
        public SqlStudioController peekabootSqlStudioController(
                PeekabootPaths paths, Studio studio, ConfigurableApplicationContext context) {
            context.addApplicationListener(new ShutdownListener(context, studio.statements()));
            return new SqlStudioController(new OwnPageOnly(paths), studio);
        }

        @Bean
        public DataSourceMatchController peekabootSqlStudioDataSourceMatchController(
                PeekabootPaths paths, Studio studio) {
            return new DataSourceMatchController(new OwnPageOnly(paths), studio);
        }
    }

    /** What runs, lays out and matches the statements, and on which connections. */
    @Configuration(proxyBeanMethods = false)
    static class EngineConfiguration {

        @Bean
        @ConditionalOnMissingBean
        StudioDataSources peekabootStudioDataSources(
                ConfigurableListableBeanFactory beanFactory, ObjectProvider<HikariPoolInfo> hikariPoolInfo) {
            return new StudioDataSources(
                    ApplicationBeans.ofType(beanFactory, DataSource.class), hikariPoolInfo.getIfAvailable());
        }

        @Bean
        @ConditionalOnMissingBean
        StudioStatements peekabootStudioStatements(
                StudioDataSources studioDataSources,
                ObjectProvider<HikariPoolInfo> hikariPoolInfo,
                PeekabootProperties properties) {
            HikariPoolInfo hikari = hikariPoolInfo.getIfAvailable();
            StudioConnections connections = new StudioConnections(
                    (dataSource, connection) -> {
                        if (hikari != null) {
                            hikari.evict(dataSource, connection);
                        }
                    },
                    studioDataSources::productOf);
            RunningStatements running = new RunningStatements();
            PlanReaders planReaders =
                    new PlanReaders(List.of(new PostgresPlanReader(), new MySqlPlanReader(), new RawPlanReader()));
            Duration timeout = properties.getSqlStudio().getTimeout();
            return new StudioStatements(
                    studioDataSources,
                    new StatementRunner(connections, running, timeout),
                    new StatementExplainer(connections, running, planReaders, timeout),
                    running);
        }

        @Bean
        @ConditionalOnMissingBean
        StudioFormatter peekabootStudioFormatter(
                StudioDataSources studioDataSources, ObjectProvider<SqlFormatter> sqlFormatter) {
            return new StudioFormatter(sqlFormatter.getIfAvailable(() -> SqlFormatter.NONE), studioDataSources);
        }

        @Bean
        @ConditionalOnMissingBean
        TracedDataSources peekabootTracedDataSources(
                ObjectProvider<TraceStore> traceStore, ObjectProvider<DataSourceMatcher> dataSourceMatcher) {
            return new TracedDataSources(traceStore::getIfAvailable, dataSourceMatcher::getIfAvailable);
        }
    }

    /** Named by string, so this module needs no compile dependency on Spring Security. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.security.web.csrf.CsrfToken")
    static class CsrfTokenConfiguration {

        @Bean
        @ConditionalOnMissingBean
        CsrfTokenReader peekabootCsrfTokenReader() {
            return new SpringSecurityCsrfTokenReader();
        }
    }

    /** {@code @ConditionalOnBean} does not see a {@code defaultCandidate = false} bean. */
    static final class AnyDataSourceCondition extends SpringBootCondition implements ConfigurationCondition {

        @Override
        public ConfigurationPhase getConfigurationPhase() {
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            ConditionMessage.Builder message = ConditionMessage.forCondition("Any DataSource");
            String[] names = BeanFactoryUtils.beanNamesForTypeIncludingAncestors(
                    Objects.requireNonNull(context.getBeanFactory()), DataSource.class, true, false);
            return names.length == 0
                    ? ConditionOutcome.noMatch(
                            message.didNotFind("DataSource bean").atAll())
                    : ConditionOutcome.match(
                            message.found("DataSource bean", "DataSource beans").items((Object[]) names));
        }
    }
}
