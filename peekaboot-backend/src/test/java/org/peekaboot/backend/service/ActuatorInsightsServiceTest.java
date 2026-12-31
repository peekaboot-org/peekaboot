package org.peekaboot.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import net.osslabz.jdbc.DatabaseProduct;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.actuator.ActuatorReadings;
import org.peekaboot.backend.actuator.InsightsSource;
import org.peekaboot.backend.actuator.parsed.ActuatorResponseParser;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.datasource.DataSourceMetadata;
import org.peekaboot.backend.datasource.DataSourceMetadataList;
import org.peekaboot.backend.dns.ReverseDns;
import org.peekaboot.backend.dns.ScriptedPtrLookup;
import org.peekaboot.backend.domain.actuator.ActuatorInsightsResponse;
import org.peekaboot.backend.domain.application.GitInfo;
import org.peekaboot.backend.domain.datasource.DataSourceInfo;
import org.peekaboot.backend.domain.health.HealthStatus;
import org.peekaboot.backend.domain.liquibase.ChangeSetExecType;
import org.peekaboot.backend.domain.liquibase.ChangeSetInfo;
import org.peekaboot.backend.domain.loggers.LoggerGroup;
import org.peekaboot.backend.domain.runtime.MachineInfo;
import org.peekaboot.backend.lifecycle.ApplicationGitProperties;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.problem.ApiProblemException;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.info.GitProperties;
import org.springframework.context.support.StaticApplicationContext;

class ActuatorInsightsServiceTest {

    private static final ReverseDns NO_LOOKUPS = ReverseDns.start(false);

    private static final Map<String, Object> PASSWORD_IN_THE_ENVIRONMENT = Map.of(
            "env",
            Map.of(
                    "propertySources",
                    List.of(Map.of(
                            "name",
                            "application.yml",
                            "properties",
                            Map.of("db.password", Map.of("value", "hunter2"))))));

    private static final Map<String, Object> HOURLY_CRON_TASK = Map.of(
            "scheduledtasks",
            Map.of(
                    "cron",
                    List.of(Map.of(
                            "expression", "0 0 * * * *", "runnable", Map.of("target", "com.example.Task.run")))));

    @AfterAll
    static void closeResolver() {
        NO_LOOKUPS.close();
    }

    @Test
    void getInsightsMapsAllSections() {
        ActuatorInsightsService service = service(Map.of(
                "health", Map.of("status", "UP", "components", Map.of()),
                "info",
                        Map.of(
                                "build", Map.of("name", "test"),
                                "os", Map.of("name", "Linux", "version", "5.15", "arch", "amd64")),
                "spring", Map.of("bootVersion", "4.0.1"),
                "env", Map.of("activeProfiles", List.of("dev")),
                "loggers", Map.of("loggers", Map.of("com.example.Foo", Map.of("effectiveLevel", "DEBUG"))),
                "flyway",
                        Map.of(
                                "contexts",
                                Map.of(
                                        "application",
                                        Map.of(
                                                "flywayBeans",
                                                Map.of(
                                                        "flyway",
                                                        Map.of(
                                                                "migrations",
                                                                List.of(Map.of(
                                                                        "version",
                                                                        "1",
                                                                        "description",
                                                                        "Initial",
                                                                        "state",
                                                                        "SUCCESS"))))))),
                "configprops",
                        Map.of(
                                "contexts",
                                Map.of(
                                        "application",
                                        Map.of(
                                                "beans",
                                                Map.of(
                                                        "myBean",
                                                        Map.of(
                                                                "prefix",
                                                                "my.config",
                                                                "properties",
                                                                Map.of("enabled", true))))))));

        ActuatorInsightsResponse response = service.getInsights(Locale.ENGLISH, false);

        assertThat(response.health().status()).isEqualTo(HealthStatus.UP);
        assertThat(response.application().springBootVersion()).isEqualTo("4.0.1");
        assertThat(response.environment().activeProfiles()).containsExactly("dev");
        assertThat(response.runtime().os()).isNotNull();
        assertThat(response.runtime().os().name()).isEqualTo("Linux");
        assertThat(response.loggers().totalCount()).isEqualTo(1);
        assertThat(response.loggers().packages())
                .extracting(LoggerGroup::packageName)
                .containsExactly("com.example");
        assertThat(response.flyway().migrations()).hasSize(1);
        assertThat(response.flyway().migrations().get(0).version()).isEqualTo("1");
        assertThat(response.config().groups()).hasSize(1);
        assertThat(response.config().groups().get(0).name()).isEqualTo("my.config");
    }

    @Test
    void getInsightsMapsDataSourcesFromInjectedMetadata() {
        DataSourceMetadata metadata = new DataSourceMetadata(
                "primaryDS", "sa", List.of(), "app", DatabaseProduct.H2, Map.of(), "H2", "2", "H2 JDBC Driver");
        ActuatorInsightsService service = service(Map.of(), new DataSourceMetadataList(List.of(metadata)));

        ActuatorInsightsResponse response = service.getInsights(Locale.ENGLISH, false);

        assertThat(response.dataSources()).hasSize(1);
        assertThat(response.dataSources().get(0).name()).isEqualTo("primaryDS");
    }

    /** The list reads its DataSources after the service is built, so the service asks it on every request. */
    @Test
    void getInsightsShowsDataSourcesThatResolveAfterConstruction() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:insights-resolved-later");
        ActuatorInsightsService service =
                service(Map.of(), DataSourceMetadataList.resolving(Map.of("primaryDS", dataSource)));

        await().untilAsserted(() -> assertThat(
                        service.getInsights(Locale.ENGLISH, false).dataSources())
                .extracting(DataSourceInfo::name)
                .containsExactly("primaryDS"));
    }

    @Test
    void getInsightsMapsLiquibaseChangeSets() {
        ActuatorInsightsService service = service(Map.of(
                "liquibase",
                Map.of(
                        "contexts",
                        Map.of(
                                "application",
                                Map.of(
                                        "liquibaseBeans",
                                        Map.of(
                                                "liquibase",
                                                Map.of(
                                                        "changeSets",
                                                        List.of(Map.of(
                                                                "id",
                                                                "create-product",
                                                                "execType",
                                                                "EXECUTED",
                                                                "orderExecuted",
                                                                1)))))))));

        ActuatorInsightsResponse response = service.getInsights(Locale.ENGLISH, false);

        assertThat(response.liquibase().changeSets())
                .extracting(ChangeSetInfo::id, ChangeSetInfo::execType)
                .containsExactly(tuple("create-product", ChangeSetExecType.EXECUTED));
    }

    @Test
    void getInsightsHandlesMissingData() {
        ActuatorInsightsService service = service(Map.of());

        ActuatorInsightsResponse response = service.getInsights(Locale.ENGLISH, false);

        assertThat(response.health().status()).isEqualTo(HealthStatus.UNKNOWN);
        assertThat(response.dataSources()).isEmpty();
        assertThat(response.liquibase().changeSets()).isEmpty();
        assertThat(response.server()).isNotNull();
    }

    /** The mappers are built inside the service, so the engine it is handed is the one that masks. */
    @Test
    void getInsightsMasksThroughTheEngineItWasGiven() {
        ActuatorInsightsService service = service(PASSWORD_IN_THE_ENVIRONMENT);

        assertThat(servedEnvironmentValue(service.getInsights(Locale.ENGLISH, false)))
                .isEqualTo("******");
    }

    @Test
    void getInsightsDescribesSchedulesInTheRequestLocale() {
        ActuatorInsightsService service = service(HOURLY_CRON_TASK);

        assertThat(scheduleDescription(service.getInsights(Locale.GERMAN, false)))
                .containsIgnoringCase("Stunde");
    }

    /** Boot's info.git reads the first git.properties on the classpath, here a dependency's. */
    @Test
    void getInsightsShowsTheApplicationsOwnGitFactsOverInfoGit() {
        Properties own = new Properties();
        own.setProperty("branch", "main");
        own.setProperty("commit.id.abbrev", "own1234");
        ActuatorInsightsService service = service(
                Map.of("info", Map.of("git", Map.of("commit", Map.of("id", "52971e1")))),
                new StaticListableBeanFactory(),
                new ApplicationGitProperties(new GitProperties(own), new StaticApplicationContext()));

        assertThat(service.getInsights(Locale.ENGLISH, false).application().git())
                .isEqualTo(new GitInfo("main", new GitInfo.Commit("own1234", null)));
    }

    /** A section that does not bind is left out like a failed read, so it cannot blank the other tabs. */
    @Test
    void getInsightsKeepsTheOtherSectionsWhenOneFailsToParse() {
        ActuatorInsightsService service = service(Map.of(
                "health", Map.of("status", Map.of("code", "UP")),
                "env", Map.of("activeProfiles", List.of("dev"))));

        try (LogCapture capture = LogCapture.attach(ActuatorResponseParser.class)) {
            ActuatorInsightsResponse response = service.getInsights(Locale.ENGLISH, false);

            assertThat(response.environment().activeProfiles()).containsExactly("dev");
            assertThat(response.health().status()).isEqualTo(HealthStatus.UNKNOWN);
            assertThat(capture.appender().list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Actuator endpoint 'health' did not parse");
        }
    }

    /** The request's unmask is never a bypass on its own: while the property is off, every request reads masked. */
    @Test
    void insightsForStaysMaskedWhateverTheRequestAsksWhileUnmaskingIsOff() {
        ActuatorInsightsService service = service(PASSWORD_IN_THE_ENVIRONMENT, new PeekabootProperties());

        assertThat(servedEnvironmentValue(service.insightsFor(null, true))).isEqualTo("******");
    }

    /** A hidden host identity is masked like a secret, so the request alone cannot reveal it either. */
    @Test
    void insightsForKeepsHostIdentityMaskedWhileUnmaskingIsOff() {
        Map<String, Object> homeInTheEnvironment = Map.of(
                "env",
                Map.of(
                        "propertySources",
                        List.of(Map.of(
                                "name",
                                "systemEnvironment",
                                "properties",
                                Map.of("HOME", Map.of("value", "/home/pk"))))));
        ActuatorInsightsService service = service(
                homeInTheEnvironment,
                new StaticListableBeanFactory(),
                notStartedYet(),
                new PeekabootProperties(),
                false);

        assertThat(servedEnvironmentValue(service.insightsFor(null, true))).isEqualTo("******");
    }

    @Test
    void insightsForUnmasksOnlyWhenThePropertyAndTheRequestBothSaySo() {
        ActuatorInsightsService service = service(PASSWORD_IN_THE_ENVIRONMENT, unmaskingEnabled());

        assertThat(servedEnvironmentValue(service.insightsFor(null, true))).isEqualTo("hunter2");
    }

    @Test
    void insightsForStaysMaskedWhenOnlyThePropertyIsSet() {
        ActuatorInsightsService service = service(PASSWORD_IN_THE_ENVIRONMENT, unmaskingEnabled());

        assertThat(servedEnvironmentValue(service.insightsFor(null, false))).isEqualTo("******");
    }

    @Test
    void insightsForDescribesACronTaskInTheRequestedLanguage() {
        ActuatorInsightsService service = service(HOURLY_CRON_TASK);

        assertThat(scheduleDescription(service.insightsFor("de", false)))
                .isEqualTo(scheduleDescription(service.getInsights(Locale.GERMAN, false)))
                .isNotEqualTo(scheduleDescription(service.getInsights(Locale.ENGLISH, false)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "  ")
    void insightsForDescribesACronTaskInEnglishWhereNoLocaleIsNamed(String locale) {
        ActuatorInsightsService service = service(HOURLY_CRON_TASK);

        assertThat(scheduleDescription(service.insightsFor(locale, false)))
                .isEqualTo(scheduleDescription(service.getInsights(Locale.ENGLISH, false)));
    }

    @Test
    void insightsForRefusesAnIllFormedLocale() {
        ActuatorInsightsService service = service(Map.of());

        assertThatThrownBy(() -> service.insightsFor("!!", false))
                .isInstanceOfSatisfying(
                        ApiProblemException.class,
                        e -> assertThat(e.problem().parameter()).isEqualTo("locale"));
    }

    private static String servedEnvironmentValue(ActuatorInsightsResponse response) {
        return response.environment()
                .propertySources()
                .getFirst()
                .properties()
                .getFirst()
                .value();
    }

    private static String scheduleDescription(ActuatorInsightsResponse response) {
        return response.scheduledTasks().tasks().getFirst().scheduleDescription();
    }

    private static PeekabootProperties unmaskingEnabled() {
        PeekabootProperties properties = new PeekabootProperties();
        properties.getUnmasking().setEnabled(true);
        return properties;
    }

    @Test
    void theMachinesAddressesAreNamedByTheGivenResolver() {
        assumeTrue(
                !MachineInfo.current().networkAddresses().isEmpty(),
                "needs a machine with at least one non-local address");
        ReverseDns resolver =
                new ScriptedPtrLookup().answerEveryOtherAddress("own.example.").resolver();
        try {
            ActuatorInsightsService service = service(
                    Map.of(),
                    new StaticListableBeanFactory(),
                    notStartedYet(),
                    new PeekabootProperties(),
                    true,
                    resolver);

            await().untilAsserted(() -> assertThat(service.getInsights(Locale.ENGLISH, false)
                            .runtime()
                            .machine()
                            .networkAddresses())
                    .allSatisfy(address -> assertThat(address.names()).containsExactly("own.example")));
        } finally {
            resolver.close();
        }
    }

    /** The real actuator service over inline sources, one per section the test supplies, and no DataSource bean. */
    private static ActuatorInsightsService service(Map<String, Object> sections) {
        return service(sections, new StaticListableBeanFactory());
    }

    private static ActuatorInsightsService service(Map<String, Object> sections, DataSourceMetadataList dataSources) {
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("dataSourceMetadataList", dataSources);
        return service(sections, beanFactory);
    }

    private static ActuatorInsightsService service(Map<String, Object> sections, PeekabootProperties properties) {
        return service(sections, new StaticListableBeanFactory(), notStartedYet(), properties);
    }

    private static ActuatorInsightsService service(
            Map<String, Object> sections, StaticListableBeanFactory beanFactory) {
        return service(sections, beanFactory, notStartedYet());
    }

    /** Unmasking at its default, off. */
    private static ActuatorInsightsService service(
            Map<String, Object> sections,
            StaticListableBeanFactory beanFactory,
            ApplicationGitProperties applicationGitProperties) {
        return service(sections, beanFactory, applicationGitProperties, new PeekabootProperties());
    }

    private static ActuatorInsightsService service(
            Map<String, Object> sections,
            StaticListableBeanFactory beanFactory,
            ApplicationGitProperties applicationGitProperties,
            PeekabootProperties properties) {
        return service(sections, beanFactory, applicationGitProperties, properties, true);
    }

    private static ActuatorInsightsService service(
            Map<String, Object> sections,
            StaticListableBeanFactory beanFactory,
            ApplicationGitProperties applicationGitProperties,
            PeekabootProperties properties,
            boolean hostDetailsShown) {
        return service(sections, beanFactory, applicationGitProperties, properties, hostDetailsShown, NO_LOOKUPS);
    }

    private static ActuatorInsightsService service(
            Map<String, Object> sections,
            StaticListableBeanFactory beanFactory,
            ApplicationGitProperties applicationGitProperties,
            PeekabootProperties properties,
            boolean hostDetailsShown,
            ReverseDns reverseDns) {
        List<InsightsSource> sources = sections.entrySet().stream()
                .map(section -> new InsightsSource(section.getKey(), section::getValue))
                .toList();
        return new ActuatorInsightsService(
                new ActuatorReadings(sources),
                new ActuatorResponseParser(),
                new MaskingEngine(),
                beanFactory.getBeanProvider(DataSourceMetadataList.class),
                applicationGitProperties,
                properties,
                hostDetailsShown,
                reverseDns);
    }

    /** An application that has not started yet, so it shows no git facts. */
    private static ApplicationGitProperties notStartedYet() {
        return new ApplicationGitProperties(null, new StaticApplicationContext());
    }
}
