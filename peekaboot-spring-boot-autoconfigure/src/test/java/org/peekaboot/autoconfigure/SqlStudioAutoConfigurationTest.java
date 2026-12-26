package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

import jakarta.servlet.Filter;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.controller.PeekabootController;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.devtoolbar.ToolbarDataProvider;
import org.peekaboot.backend.mapper.trace.SqlFormatter;
import org.peekaboot.backend.security.DashboardAccess;
import org.peekaboot.backend.security.DashboardCredentials;
import org.peekaboot.backend.security.SecurityPosture;
import org.peekaboot.backend.sqlstudio.web.CsrfTokenReader;
import org.peekaboot.backend.sqlstudio.web.DataSourceMatchController;
import org.peekaboot.backend.sqlstudio.web.OwnPageOnly;
import org.peekaboot.backend.sqlstudio.web.SqlStudioController;
import org.peekaboot.backend.sqlstudio.web.Studio;
import org.peekaboot.backend.sqlstudio.web.StudioDataSources;
import org.peekaboot.backend.sqlstudio.web.StudioFormatter;
import org.peekaboot.backend.sqlstudio.web.StudioStatements;
import org.peekaboot.backend.sqlstudio.web.TracedDataSources;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.ReducedClassPath;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanDefinitionCustomizer;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.servlet.autoconfigure.MultipartAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.context.servlet.AnnotationConfigServletWebApplicationContext;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurationSupport;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

class SqlStudioAutoConfigurationTest {

    private static final String RUN = SqlStudioController.PATH + "/run";

    private static final BeanDefinitionCustomizer NO_DEFAULT_CANDIDATE =
            definition -> ((AbstractBeanDefinition) definition).setDefaultCandidate(false);

    private final WebApplicationContextRunner withoutDataSource = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    DispatcherServletAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    PeekabootPathsAutoConfiguration.class,
                    PeekabootAutoConfiguration.class,
                    PeekabootStorageAutoConfiguration.class,
                    PeekabootSecurityAutoConfiguration.class,
                    SqlStudioAutoConfiguration.class))
            .withPropertyValues("peekaboot.enabled=true", "peekaboot.sql-studio.enabled=true");

    private final WebApplicationContextRunner contextRunner =
            withoutDataSource.withBean("orders", DataSource.class, SqlStudioAutoConfigurationTest::h2);

    @Test
    void servesSqlStudioWithTheSwitchOnAndADataSource() {
        contextRunner.run(context -> assertServed(context, true));
    }

    @ParameterizedTest
    @CsvSource({"peekaboot.sql-studio.enabled=false", "peekaboot.enabled=false"})
    void staysOffWithASwitchOff(String property) {
        contextRunner
                .withPropertyValues(property)
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .doesNotHaveBean(SqlStudioController.class)
                        .doesNotHaveBean(DataSourceMatchController.class));
    }

    @Test
    void theFeatureIsPublishedAsOffWithTheSwitchOff() {
        contextRunner
                .withPropertyValues("peekaboot.sql-studio.enabled=false")
                .run(context -> assertServed(context, false));
    }

    /** The overlay on an application page asks no endpoint, so the bar's own data carries the feature. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theToolbarSaysWhetherSqlStudioIsServed(boolean served) {
        contextRunner
                .withConfiguration(AutoConfigurations.of(DevToolbarAutoConfiguration.class))
                .withPropertyValues("peekaboot.dev-toolbar.enabled=true", "peekaboot.sql-studio.enabled=" + served)
                .run(context -> assertThat(PeekabootJson.MAPPER
                                .readTree(context.getBean(ToolbarDataProvider.class)
                                        .getIdleModeJson("/peekaboot", List.of()))
                                .at("/features/sqlStudio")
                                .asBoolean())
                        .isEqualTo(served));
    }

    /** The bar is a servlet filter, created with the web server and ahead of the beans SQL Studio needs. */
    @Test
    void theToolbarDoesNotCreateTheDataSources() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(DevToolbarAutoConfiguration.class))
                .withPropertyValues("peekaboot.dev-toolbar.enabled=true")
                .withInitializer(context ->
                        context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
                .run(context -> {
                    context.getBean(ToolbarDataProvider.class);

                    assertThat(context.getBeanFactory().containsSingleton("orders"))
                            .isFalse();
                });
    }

    @Test
    void staysOffWithoutADataSource() {
        withoutDataSource.run(context -> assertServed(context, false));
    }

    /** Spring MVC then calls no configurer, so there is no dashboard page to serve either. */
    @Test
    void staysOffWhereTheApplicationsOwnMvcSetupIgnoresTheDashboard() {
        contextRunner.withUserConfiguration(OwnMvcSetup.class).run(context -> assertServed(context, false));
    }

    /** A rule of the application's own guards nothing where Peekaboot's security, which asks it, is excluded. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void staysOffWhereNothingAsksTheDashboardsAccessRule(boolean ownRule) {
        WebApplicationContextRunner withoutSecurity = new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DispatcherServletAutoConfiguration.class,
                        WebMvcAutoConfiguration.class,
                        PeekabootPathsAutoConfiguration.class,
                        PeekabootAutoConfiguration.class,
                        SqlStudioAutoConfiguration.class))
                .withPropertyValues("peekaboot.enabled=true", "peekaboot.sql-studio.enabled=true")
                .withBean("orders", DataSource.class, SqlStudioAutoConfigurationTest::h2);
        (ownRule ? withoutSecurity.withBean(DashboardAccess.class, DashboardAccess::open) : withoutSecurity)
                .run(context -> assertServed(context, false));
    }

    /** As in an application whose DataSources all have a qualifier. */
    @Test
    void servesDataSourcesOfWhichNoneIsADefaultCandidate() {
        withoutDataSource
                .withBean("inventory", DataSource.class, SqlStudioAutoConfigurationTest::h2, NO_DEFAULT_CANDIDATE)
                .run(context -> {
                    assertServed(context, true);
                    assertThat(namesOfDataSources(context)).containsExactly("inventory");
                });
    }

    @Test
    void listsDataSourcesThatAreNoDefaultCandidates() {
        contextRunner
                .withBean("inventory", DataSource.class, SqlStudioAutoConfigurationTest::h2, NO_DEFAULT_CANDIDATE)
                .run(context ->
                        assertThat(namesOfDataSources(context)).containsExactlyInAnyOrder("orders", "inventory"));
    }

    /** Its warning about a pool it cannot recognise is logged once per instance. */
    @Test
    void sharesOneHikariPoolInfoWithTheLifecycle() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(HikariPoolInfo.class));
        contextRunner
                .withConfiguration(AutoConfigurations.of(PeekabootLifecycleAutoConfiguration.class))
                .run(context -> assertThat(context).hasSingleBean(HikariPoolInfo.class));
    }

    @Test
    void theOriginCheckStandsInFrontOfTheEndpoints() {
        contextRunner.run(context -> {
            assertThat(run(context, "same-origin", "application/json", "select 1")
                            .getStatus())
                    .isEqualTo(200);
            assertThat(run(context, "same-site", "application/json", "select 1").getStatus())
                    .isEqualTo(403);
            assertThat(run(context, "same-origin", "text/plain", "select 1").getStatus())
                    .isEqualTo(415);
        });
    }

    /** Whoever the dashboard turns away learns nothing of the checks behind it. */
    @Test
    void theDashboardsAccessRuleIsAskedFirst() {
        contextRunner
                .withBean(DashboardAccess.class, () -> (request, response) -> {
                    response.setStatus(401);
                    return false;
                })
                .run(context -> assertThat(run(context, "cross-site", "application/json", "select 1")
                                .getStatus())
                        .isEqualTo(401));
    }

    @ParameterizedTest
    @ValueSource(strings = {RUN, SecondHandlerMapping.PREFIX + RUN})
    void theGuardStandsInFrontWhateverMappingServesTheEndpoints(String path, @TempDir Path storageDir) {
        contextRunner
                .withUserConfiguration(SecondHandlerMapping.Prefixed.class, SecondHandlerMapping.Ahead.class)
                .withPropertyValues(
                        "peekaboot.security.enabled=true",
                        "peekaboot.storage.enabled=true",
                        "peekaboot.storage.dir=" + storageDir)
                .run(context -> {
                    DashboardCredentials credentials = context.getBean(DashboardCredentials.class);
                    Consumer<HttpHeaders> signIn =
                            headers -> headers.setBasicAuth(credentials.username(), credentials.plaintext());

                    assertThat(answer(context, select(path, "same-origin")).getStatus())
                            .isEqualTo(401);
                    assertThat(answer(context, select(path, "same-origin").headers(signIn))
                                    .getStatus())
                            .isEqualTo(RUN.equals(path) ? 200 : 403);
                    assertThat(answer(context, select(path, "cross-site").headers(signIn))
                                    .getStatus())
                            .isEqualTo(403);
                });
    }

    /** With the guard off, the application's own security covers the dashboard's path and no other. */
    @Test
    void aPrefixedPathIsRefusedOnADeploymentWithTheGuardOff() {
        contextRunner
                .withInitializer(DetectedLaunches.as(LocalDevDetector.LaunchKind.DEPLOYMENT))
                .withUserConfiguration(SecondHandlerMapping.Prefixed.class)
                .withPropertyValues("peekaboot.security.enabled=false")
                .run(context -> {
                    MockHttpServletResponse refused =
                            answer(context, select(SecondHandlerMapping.PREFIX + RUN, "same-origin"));

                    assertThat(refused.getStatus()).isEqualTo(403);
                    assertThat(refused.getContentAsString()).contains("own-page-only");
                    assertThat(answer(context, select(RUN, "same-origin")).getStatus())
                            .isEqualTo(200);
                });
    }

    /** Each needs the application's mappings before Peekaboot's paths are there, which made Spring drop an interceptor. */
    @ParameterizedTest
    @ValueSource(classes = {ServletThatNeedsTheMappings.class, PathsThatNeedTheMappings.class, EarlyMapping.class})
    void theOwnPageCheckHoldsWhateverOrderTheBeansAreCreatedIn(Class<?> setup) {
        contextRunner
                .withInitializer(DetectedLaunches.as(LocalDevDetector.LaunchKind.DEPLOYMENT))
                .withConfiguration(AutoConfigurations.of(MultipartAutoConfiguration.class))
                .withUserConfiguration(SecondHandlerMapping.Prefixed.class, SecondHandlerMapping.Ahead.class, setup)
                .withPropertyValues("peekaboot.security.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(answer(context, select(RUN, "same-origin")).getStatus())
                            .isEqualTo(200);
                    assertThat(answer(context, select(RUN, "same-site")).getStatus())
                            .isEqualTo(403);
                    assertThat(answer(context, select(SecondHandlerMapping.PREFIX + RUN, "same-origin"))
                                    .getStatus())
                            .isEqualTo(403);
                });
    }

    @ParameterizedTest
    @ValueSource(classes = {ServletThatNeedsTheMappings.class, PathsThatNeedTheMappings.class, EarlyMapping.class})
    void theGuardAnswersFirstWhateverOrderTheBeansAreCreatedIn(Class<?> setup, @TempDir Path storageDir) {
        contextRunner
                .withConfiguration(AutoConfigurations.of(MultipartAutoConfiguration.class))
                .withUserConfiguration(SecondHandlerMapping.Prefixed.class, SecondHandlerMapping.Ahead.class, setup)
                .withPropertyValues(
                        "peekaboot.security.enabled=true",
                        "peekaboot.storage.enabled=true",
                        "peekaboot.storage.dir=" + storageDir)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    DashboardCredentials credentials = context.getBean(DashboardCredentials.class);
                    for (String path : List.of(RUN, SecondHandlerMapping.PREFIX + RUN)) {
                        MockHttpServletRequestBuilder signedIn = select(path, "same-site")
                                .headers(headers ->
                                        headers.setBasicAuth(credentials.username(), credentials.plaintext()));

                        assertThat(answer(context, select(path, "same-site")).getStatus())
                                .as(path)
                                .isEqualTo(401);
                        assertThat(answer(context, signedIn).getStatus())
                                .as(path)
                                .isEqualTo(403);
                    }
                });
    }

    /** Asked of the mapping, so a route added later is held to it too. */
    @ParameterizedTest
    @CsvSource({"same-site, application/json", "cross-site, application/x-www-form-urlencoded"})
    void noRouteReadsABodyOrConnectsForARefusedRequest(String site, String contentType) {
        AtomicInteger connections = new AtomicInteger();
        AtomicInteger bodies = new AtomicInteger();
        withoutDataSource
                .withBean("orders", DataSource.class, () -> new DelegatingDataSource(h2()) {
                    @Override
                    public Connection getConnection() throws SQLException {
                        connections.incrementAndGet();
                        return super.getConnection();
                    }
                })
                .run(context -> {
                    MockMvc mvc = webAppContextSetup(context)
                            .addFilters(countingBodies(bodies))
                            .build();
                    assertThat(mvc.perform(select(RUN, "same-origin"))
                                    .andReturn()
                                    .getResponse()
                                    .getStatus())
                            .isEqualTo(200);
                    assertThat(connections).as("the control connects").hasPositiveValue();
                    assertThat(bodies).as("the control is read").hasPositiveValue();
                    connections.set(0);
                    bodies.set(0);

                    List<RequestMappingInfo> routes = studioRoutes(context);
                    assertThat(routes).hasSizeGreaterThanOrEqualTo(8);
                    for (RequestMappingInfo route : routes) {
                        HttpMethod method = HttpMethod.valueOf(route.getMethodsCondition()
                                .getMethods()
                                .iterator()
                                .next()
                                .name());
                        String path = route.getPatternValues().iterator().next();
                        MockHttpServletResponse refused = mvc.perform(MockMvcRequestBuilders.request(method, path)
                                        .queryParam("unknown", "x")
                                        .header("X-Peekaboot-Sql-Studio", "1")
                                        .header("Sec-Fetch-Site", site)
                                        .contentType(contentType)
                                        .content("{"))
                                .andReturn()
                                .getResponse();

                        assertThat(refused.getStatus()).as(path).isEqualTo(403);
                        assertThat(refused.getContentAsString()).as(path).contains("own-page-only");
                    }
                    assertThat(connections).hasValue(0);
                    assertThat(bodies).hasValue(0);
                });
    }

    /** A foreign Host is a name that DNS rebinding points at this machine: same origin to the browser. */
    @ParameterizedTest
    @CsvSource({
        "127.0.0.1, localhost,    200",
        "127.0.0.1, evil.example, 403",
        "10.0.0.9,  localhost,    403",
    })
    void aLocalLaunchAnswersThisMachineOnly(String client, String host, int status) {
        contextRunner
                .withInitializer(DetectedLaunches.as(LocalDevDetector.LaunchKind.LOCAL_DEV))
                .withUserConfiguration(SecondHandlerMapping.Ahead.class)
                .withPropertyValues("peekaboot.security.enabled=false")
                .run(context -> {
                    MockHttpServletResponse response = answer(
                            context,
                            select(RUN, "same-origin").remoteAddress(client).header("Host", host));

                    assertThat(response.getStatus()).isEqualTo(status);
                    assertThat(response.getContentAsString()).doesNotContain("own-page-only");
                });
    }

    /** At a path of its own, since the application's class has no checks but those it inherits. */
    @ParameterizedTest
    @CsvSource({
        "127.0.0.1, localhost,    own-page-only",
        "127.0.0.1, evil.example, ",
        "10.0.0.9,  localhost,    ",
    })
    void theApplicationsSubclassIsHeldToTheSameRules(String client, String host, String reason) {
        contextRunner
                .withInitializer(DetectedLaunches.as(LocalDevDetector.LaunchKind.LOCAL_DEV))
                .withPropertyValues("peekaboot.security.enabled=false")
                .withBean(StudioAtAPathOfItsOwn.class)
                .run(context -> {
                    MockHttpServletResponse response = answer(
                            context,
                            select("/acme/run", "same-origin")
                                    .remoteAddress(client)
                                    .header("Host", host));

                    assertThat(response.getStatus()).isEqualTo(403);
                    assertThat(response.getContentAsString().contains("own-page-only"))
                            .isEqualTo(reason != null);
                });
    }

    /** Spring MVC refuses two handlers for one path, so the application's class cannot stand in unseen. */
    @Test
    void theApplicationsSubclassDoesNotReplaceTheEndpoints() {
        try (LogCapture refreshWarnings = LogCapture.attach(AnnotationConfigServletWebApplicationContext.class)) {
            contextRunner
                    .withBean(ApplicationsStudio.class)
                    .run(context -> assertThat(context)
                            .getFailure()
                            .rootCause()
                            .hasMessageContaining("Ambiguous mapping")
                            .hasMessageContaining(SqlStudioController.PATH));

            refreshWarnings.assertRefreshCancelled("Ambiguous mapping");
        }
    }

    @Test
    void theTimeoutIsTheConfiguredOne() {
        contextRunner
                .withPropertyValues("peekaboot.sql-studio.timeout=1s")
                .run(context -> assertThat(run(
                                        context,
                                        "same-origin",
                                        "application/json",
                                        "select sum(x) from system_range(1, 1000000000000)")
                                .getStatus())
                        .isEqualTo(504));
    }

    /** A context hears its children close too, the one of a management port for example. */
    @Test
    void onlyTheEndOfItsOwnContextEndsTheStatements() {
        contextRunner.run(context -> {
            context.publishEvent(new ContextClosedEvent(new StaticApplicationContext()));
            assertThat(answer(context, select(RUN, "same-origin")).getStatus()).isEqualTo(200);

            context.publishEvent(new ContextClosedEvent(context.getSourceApplicationContext()));
            MockHttpServletResponse refused = answer(
                    context,
                    select(RUN, "same-origin")
                            .content("{\"id\":\"b\",\"dataSource\":\"orders\",\"sql\":\"select 1\",\"commit\":false}"));
            assertThat(refused.getStatus()).isEqualTo(422);
            assertThat(refused.getContentAsString()).contains("The application is shutting down");
        });
    }

    @Test
    void aDeploymentWithTheGuardOffIsWarnedAboutIt() {
        contextRunner
                .withInitializer(DetectedLaunches.as(LocalDevDetector.LaunchKind.DEPLOYMENT))
                .withPropertyValues("peekaboot.security.enabled=false")
                .run(context -> assertThat(
                                context.getBean(SecurityPosture.class).report())
                        .hasValueSatisfying(report -> {
                            assertThat(report.level()).isEqualTo(SecurityPosture.Level.WARN);
                            assertThat(report.text()).containsOnlyOnce("peekaboot.sql-studio.enabled");
                        }));
        contextRunner
                .withInitializer(DetectedLaunches.as(LocalDevDetector.LaunchKind.DEPLOYMENT))
                .withPropertyValues("peekaboot.security.enabled=false", "peekaboot.sql-studio.enabled=false")
                .run(context -> assertThat(
                                context.getBean(SecurityPosture.class).report())
                        .hasValueSatisfying(
                                report -> assertThat(report.text()).doesNotContain("peekaboot.sql-studio.enabled")));
    }

    @Test
    void startsWithoutSpringSecurityHikariOrHibernate() throws IOException {
        try (URLClassLoader bare = ReducedClassPath.without("HikariCP-", "hibernate-core-", "spring-security-")) {
            assertThat(ClassUtils.isPresent("com.zaxxer.hikari.HikariDataSource", bare))
                    .isFalse();
            assertThat(ClassUtils.isPresent("org.springframework.security.web.csrf.CsrfToken", bare))
                    .isFalse();

            assertThatCode(() -> ReducedLaunch.run(SqlStudioBareClassPathLaunch.class, bare))
                    .doesNotThrowAnyException();
        }
    }

    private static void assertServed(AssertableWebApplicationContext context, boolean served) throws Exception {
        assertThat(context).hasNotFailed();
        assertThat(context.getBeansOfType(SqlStudioController.class)).hasSize(served ? 1 : 0);
        assertThat(context.getBeansOfType(DataSourceMatchController.class)).hasSize(served ? 1 : 0);
        assertThat(context.getBean(PeekabootController.class).getFeatures().sqlStudio())
                .isEqualTo(served);
        try (LogCapture _ = LogCapture.attach("org.springframework.web.servlet.PageNotFound", null)) {
            assertThat(webAppContextSetup(context)
                            .build()
                            .perform(get(SqlStudioController.PATH + "/data-sources")
                                    .header("X-Peekaboot-Sql-Studio", "1"))
                            .andReturn()
                            .getResponse()
                            .getStatus())
                    .isEqualTo(served ? 200 : 404);
        }
    }

    private static MockHttpServletResponse run(
            AssertableWebApplicationContext context, String site, String contentType, String sql) throws Exception {
        return answer(context, post(RUN, site, contentType, sql));
    }

    private static MockHttpServletRequestBuilder select(String path, String site) {
        return post(path, site, "application/json", "select 1");
    }

    private static MockHttpServletRequestBuilder post(String path, String site, String contentType, String sql) {
        return MockMvcRequestBuilders.post(path)
                .header("X-Peekaboot-Sql-Studio", "1")
                .header("Sec-Fetch-Site", site)
                .contentType(contentType)
                .content(PeekabootJson.MAPPER.writeValueAsString(
                        Map.of("id", "a", "dataSource", "orders", "sql", sql, "commit", false)));
    }

    private static MockHttpServletResponse answer(
            AssertableWebApplicationContext context, MockHttpServletRequestBuilder request) throws Exception {
        return webAppContextSetup(context).build().perform(request).andReturn().getResponse();
    }

    private static List<RequestMappingInfo> studioRoutes(AssertableWebApplicationContext context) {
        return context
                .getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class)
                .getHandlerMethods()
                .entrySet()
                .stream()
                .map(Map.Entry::getKey)
                .filter(route -> route.getPatternValues().stream()
                        .anyMatch(path -> path.startsWith(SqlStudioController.PATH + "/")))
                .toList();
    }

    /** A container reads a form's body for its parameters. */
    private static Filter countingBodies(AtomicInteger bodies) {
        return (request, response, chain) -> chain.doFilter(
                new HttpServletRequestWrapper((HttpServletRequest) request) {
                    @Override
                    public ServletInputStream getInputStream() throws IOException {
                        bodies.incrementAndGet();
                        return super.getInputStream();
                    }

                    @Override
                    public Map<String, String[]> getParameterMap() {
                        if (MediaType.APPLICATION_FORM_URLENCODED_VALUE.equals(getContentType())) {
                            bodies.incrementAndGet();
                        }
                        return super.getParameterMap();
                    }
                },
                response);
    }

    private static List<String> namesOfDataSources(AssertableWebApplicationContext context) throws Exception {
        return PeekabootJson.MAPPER
                .readTree(answer(
                                context,
                                get(SqlStudioController.PATH + "/data-sources").header("X-Peekaboot-Sql-Studio", "1"))
                        .getContentAsString())
                .path("dataSources")
                .findValuesAsString("name");
    }

    private static DataSource h2() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:studio");
        return dataSource;
    }

    static class ApplicationsStudio extends SqlStudioController {

        ApplicationsStudio(PeekabootPaths paths, StudioDataSources dataSources, StudioStatements statements) {
            super(
                    new OwnPageOnly(paths),
                    new Studio(
                            dataSources,
                            new TracedDataSources(() -> null, () -> null),
                            statements,
                            new StudioFormatter(SqlFormatter.NONE, dataSources),
                            CsrfTokenReader.NONE));
        }
    }

    @RequestMapping("/acme")
    static class StudioAtAPathOfItsOwn extends ApplicationsStudio {

        StudioAtAPathOfItsOwn(PeekabootPaths paths, StudioDataSources dataSources, StudioStatements statements) {
            super(paths, dataSources, statements);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnMvcSetup extends WebMvcConfigurationSupport {}

    @Configuration(proxyBeanMethods = false)
    static class ServletThatNeedsTheMappings {

        @Bean
        DispatcherServletRegistrationBean dispatcherServletRegistration(
                DispatcherServlet dispatcherServlet,
                @SuppressWarnings("unused") @Qualifier("prefixedHandlerMapping") HandlerMapping prefixed,
                @SuppressWarnings("unused") @Qualifier("handlerMappingAhead") HandlerMapping ahead) {
            return new DispatcherServletRegistrationBean(dispatcherServlet, "/");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class PathsThatNeedTheMappings {

        @Bean
        PeekabootPaths applicationsPaths(
                @SuppressWarnings("unused") @Qualifier("prefixedHandlerMapping") HandlerMapping prefixed,
                @SuppressWarnings("unused") @Qualifier("handlerMappingAhead") HandlerMapping ahead) {
            return PeekabootPaths.defaults();
        }
    }

    @SuppressWarnings("PMD.InstantiableUtilityClass") // a configuration class holds only static beans
    @Configuration(proxyBeanMethods = false)
    static class EarlyMapping {

        @Bean
        static BeanFactoryPostProcessor mappingsBeforeAnyOtherBean() {
            return beanFactory -> {
                beanFactory.getBean("prefixedHandlerMapping");
                beanFactory.getBean("handlerMappingAhead");
            };
        }
    }
}
