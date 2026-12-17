package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.osslabz.jdbc.DatabaseProduct;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.backend.datasource.DataSourceMetadata;
import org.peekaboot.backend.datasource.DataSourceMetadataList;
import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.peekaboot.backend.lifecycle.ApplicationReadyListener;
import org.peekaboot.backend.lifecycle.ApplicationStoppedListener;
import org.peekaboot.backend.lifecycle.BuildInfoProvider;
import org.peekaboot.backend.lifecycle.LifecycleEvent;
import org.peekaboot.backend.lifecycle.LifecycleEventLog;
import org.peekaboot.backend.lifecycle.LifecycleEventRecorder;
import org.peekaboot.backend.lifecycle.LifecycleRuns;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.info.ProjectInfoAutoConfiguration;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.info.GitProperties;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Verifies that the lifecycle auto-configuration is ordered after the Boot
 * auto-configuration providing the bean its condition depends on (DataSource).
 * Without explicit ordering, alphabetical sorting evaluates org.peekaboot.*
 * conditions before org.springframework.* registers that bean, so it could
 * never match.
 */
class PeekabootLifecycleAutoConfigurationTest {

    private LogCapture stopBanner;
    private LogCapture hikariStartStopChatter;
    private LogCapture hikariConnectionChatter;

    /**
     * Nearly every test here runs a context carrying the stopped-banner listener, and
     * run() closes that context; DataSourceAutoConfiguration in the runner additionally
     * starts and stops a Hikari pool inside run(). All of it logs at INFO, so it is
     * captured per test rather than reaching the console.
     */
    @BeforeEach
    void captureContextChatter() {
        stopBanner = LogCapture.attach(ApplicationStoppedListener.class);
        hikariStartStopChatter = LogCapture.attach(HikariDataSource.class);
        hikariConnectionChatter = LogCapture.attach(HikariPool.class);
    }

    @AfterEach
    void releaseContextChatterCapture() {
        hikariConnectionChatter.close();
        hikariStartStopChatter.close();
        stopBanner.close();
    }

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    PeekabootLifecycleAutoConfiguration.class,
                    PeekabootStorageAutoConfiguration.class,
                    ProjectInfoAutoConfiguration.class,
                    org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class))
            .withPropertyValues("peekaboot.enabled=true");

    /** The banner masks connection parameters, so a plain non-web application gets the engine too. */
    @Test
    void theBannerGetsTheMaskingEngineInANonWebApplication() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(MaskingEngine.class));
    }

    @Test
    void buildInfoProviderUsesBuildPropertiesWhenAvailable() {
        contextRunner
                .withPropertyValues("spring.info.build.location=classpath:test-build-info.properties")
                .run(context -> {
                    assertThat(context).hasBean("peekabootBuildInfoProvider");
                    assertThat(context.getBean(BuildInfoProvider.class).getFormattedInfo())
                            .isEqualTo("org.peekaboot:lifecycle-test-app:1.2.3");
                });
    }

    /** The same bean, reporting no build info, so an application without build-info.properties still gets its banners. */
    @Test
    void buildInfoProviderReportsNoBuildInfoWithoutBuildProperties() {
        contextRunner.run(context -> {
            assertThat(context).hasBean("peekabootBuildInfoProvider");
            assertThat(context).hasSingleBean(BuildInfoProvider.class);
            assertThat(context.getBean(BuildInfoProvider.class).getFormattedInfo())
                    .isEqualTo("Build information not available");
        });
    }

    @Test
    void dataSourceMetadataListCreatedForAutoConfiguredDataSource() {
        contextRunner
                .withPropertyValues("spring.datasource.url=jdbc:h2:mem:lifecycletest;DB_CLOSE_DELAY=-1")
                .run(context -> {
                    assertThat(context).hasSingleBean(DataSourceMetadataList.class);
                    assertThat(context).hasSingleBean(ApplicationReadyListener.class);
                });
    }

    /**
     * Spring resolves a {@code List<DataSourceMetadata>} by collecting the
     * {@code DataSourceMetadata} beans first and falls back to a list bean only when there
     * are none, so one application bean of that type would replace the whole
     * auto-configured list with itself. The list is a bean type of its own to stay clear of
     * that.
     */
    @Test
    void anApplicationDataSourceMetadataBeanDoesNotReplaceTheAutoConfiguredList() {
        contextRunner
                .withPropertyValues("spring.datasource.url=jdbc:h2:mem:lifecyclelist;DB_CLOSE_DELAY=-1")
                .withUserConfiguration(StrayMetadataBeanConfig.class)
                .run(context -> assertThat(readyBanner(context)).contains(" DB Connection [dataSource]"));
    }

    /** Spring drops {@code defaultCandidate = false} beans from plain Map injection. */
    @Test
    void aDataSourceThatIsNoDefaultCandidateIsStillListed() {
        contextRunner
                .withPropertyValues("spring.datasource.url=jdbc:h2:mem:lifecycleprimary;DB_CLOSE_DELAY=-1")
                .withUserConfiguration(SecondaryDataSourceConfig.class)
                .run(context -> {
                    assertThat(context.getBean(DataSourceMetadataList.class).dataSourceNames())
                            .containsExactlyInAnyOrder("dataSource", "secondaryDataSource");
                    String banner = readyBanner(context);
                    assertThat(banner).contains(" DB Connection [secondaryDataSource]");
                    assertThat(banner.split(" DB Pool: minimumIdle=", -1)).hasSize(3);
                });
    }

    @Test
    void theStoppedBannerIsRegisteredAlongsideTheReadyOne() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(ApplicationStoppedListener.class));
    }

    @Test
    void theEventLogIsWiredAndRunsInMemoryUntilStorageIsEnabled() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(LifecycleEventLog.class);
            assertThat(context).hasSingleBean(LifecycleEventRecorder.class);
            assertThat(context).hasSingleBean(LifecycleRuns.class);
            assertThat(context.getBean(LifecycleEventLog.class).events()).isEmpty();
        });
    }

    @Test
    void bannersStillWorkWithNoStorageBeanAtAll() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        PeekabootLifecycleAutoConfiguration.class,
                        ProjectInfoAutoConfiguration.class,
                        org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class))
                .withPropertyValues("peekaboot.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(ApplicationReadyListener.class);
                    assertThat(context).hasSingleBean(ApplicationStoppedListener.class);
                    assertThat(context).doesNotHaveBean(LifecycleEventLog.class);
                    assertThat(context).doesNotHaveBean(LifecycleEventRecorder.class);
                    assertThat(context).doesNotHaveBean(LifecycleRuns.class);
                });
    }

    @Test
    void canBeDisabledViaProperty() {
        contextRunner
                .withPropertyValues("peekaboot.lifecycle.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ApplicationReadyListener.class));
    }

    @Test
    void disabledWhenPeekabootGloballyDisabled() {
        contextRunner
                .withPropertyValues("peekaboot.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ApplicationReadyListener.class));
    }

    @Test
    void theReadyBannerReportsTheHikariPoolWhenHikariIsOnTheClasspath() {
        contextRunner
                .withPropertyValues("spring.datasource.url=jdbc:h2:mem:lifecyclepool;DB_CLOSE_DELAY=-1")
                .run(context -> {
                    assertThat(context).hasSingleBean(HikariPoolInfo.class);
                    assertThat(readyBanner(context)).contains(" DB Pool: minimumIdle=");
                });
    }

    /** The banner lands in the Logs tab, so the switch reaches it in a non-web application too. */
    @ParameterizedTest
    @CsvSource({"true, true", "false, false"})
    void theReadyBannerFollowsTheHostDetailsSwitch(boolean hostDetailsEnabled, boolean processUserShown) {
        contextRunner
                .withPropertyValues("peekaboot.insights.host-details.enabled=" + hostDetailsEnabled)
                .run(context -> assertThat(readyBanner(context).contains(" Process User:"))
                        .isEqualTo(processUserShown));
    }

    /**
     * An application on another pool (tomcat-jdbc, DBCP2, a JNDI DataSource) has no HikariCP
     * on its classpath. The banner must still be logged with the DataSource's details, minus
     * the pool lines - a NoClassDefFoundError inside the ApplicationReadyEvent listener would
     * fail the whole start.
     */
    @Test
    void theReadyBannerSurvivesADataSourceOnAnotherPoolWithoutHikariOnTheClasspath() {
        contextRunner
                .withClassLoader(new FilteredClassLoader(HikariDataSource.class))
                .withUserConfiguration(PlainH2DataSourceConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(HikariPoolInfo.class);
                    assertThat(readyBanner(context))
                            .contains(" DB Connection [plainDataSource]")
                            .contains(" DB Version: H2")
                            .doesNotContain("DB Pool");
                });
    }

    /** A database that is down or slow would otherwise hold the start for the pool's timeout. */
    @Test
    void noConnectionIsOpenedWhileTheContextStarts() {
        try (LogCapture capture = LogCapture.attach(DataSourceMetadataList.class)) {
            contextRunner.withUserConfiguration(BrokenDataSourceConfig.class).run(context -> {
                assertThat(context).hasNotFailed();
                verify(context.getBean("brokenDataSource", DataSource.class), never())
                        .getConnection();
            });

            assertThat(capture.appender().list).isEmpty();
        }
    }

    /** The ready banner is the first reader, so a database that is down is reported there, after the start. */
    @Test
    void aBrokenDataSourceIsNamedOnTheBannerAndWarnedOnce() {
        try (LogCapture capture = LogCapture.attach(DataSourceMetadataList.class)) {
            contextRunner
                    .withUserConfiguration(BrokenDataSourceConfig.class)
                    .run(context -> assertThat(readyBanner(context))
                            .contains(" DB Connection [brokenDataSource]: no connection yet")
                            .doesNotContain("No database configured"));

            // awaited: the banner stops waiting for a read after two seconds, and the read warns when it ends
            await().untilAsserted(() -> assertThat(capture.events())
                    .singleElement()
                    .satisfies(event -> {
                        assertThat(event.getLevel()).isEqualTo(Level.WARN);
                        assertThat(event.getFormattedMessage())
                                .isEqualTo("Failed to extract metadata from DataSource 'brokenDataSource': db down");
                    }));
        }
    }

    /**
     * Boot reads the first git.properties on the classpath. For an application without one of
     * its own, that is a dependency's, and jdbc-url-parser, which Peekaboot brings, ships one.
     */
    @Test
    void aDependencysGitPropertiesIsNotRecordedAsTheApplicationsBuild(@TempDir Path directory) throws IOException {
        try (URLClassLoader classpath = GitPropertiesFixture.withDependencyShippingGitProperties(directory)) {
            contextRunner.withClassLoader(classpath).run(context -> {
                assertThat(context)
                        .as("Boot reads a dependency's git.properties")
                        .hasSingleBean(GitProperties.class);
                assertThat(recordedStart(context, directory).git()).isEmpty();
            });
        }
    }

    /** spring.info.git.location is the host naming its build's file, wherever that file sits. */
    @Test
    void aGitPropertiesTheHostLocatesIsRecordedWhereverItSits(@TempDir Path directory) throws IOException {
        try (URLClassLoader classpath = GitPropertiesFixture.withDependencyShippingGitProperties(directory)) {
            contextRunner
                    .withClassLoader(classpath)
                    .withPropertyValues("spring.info.git.location=jar:"
                            + directory
                                    .resolve(GitPropertiesFixture.DEPENDENCY_JAR)
                                    .toUri() + "!/git.properties")
                    .run(context -> assertThat(recordedStart(context, directory).git())
                            .containsEntry("commit.id.abbrev", "dep1234")
                            .containsEntry("build.version", "9.9.9"));
        }
    }

    /**
     * Publishes the started and ready events of an application whose classpath is the dependency jar
     * in {@code directory} alone, and returns the event it records.
     */
    private static LifecycleEvent recordedStart(AssertableApplicationContext context, Path directory)
            throws IOException {
        ConfigurableApplicationContext source = context.getSourceApplicationContext();
        GitPropertiesFixture.publishStarted(source, directory.resolve(GitPropertiesFixture.DEPENDENCY_JAR));
        context.getBean(LifecycleEventRecorder.class)
                .onReady(new ApplicationReadyEvent(
                        new SpringApplication(PeekabootLifecycleAutoConfigurationTest.class),
                        new String[0],
                        source,
                        Duration.ZERO));
        LifecycleEventLog eventLog = context.getBean(LifecycleEventLog.class);
        await().atMost(Duration.ofSeconds(5)).until(() -> eventLog.events().size() == 1);
        return eventLog.events().getFirst();
    }

    /** Fires the ApplicationReadyEvent at the context's listener and returns the banner it logs. */
    private static String readyBanner(AssertableApplicationContext context) {
        try (LogCapture capture = LogCapture.attach(ApplicationReadyListener.class)) {
            ApplicationReadyEvent event = new ApplicationReadyEvent(
                    new SpringApplication(), new String[0], context.getSourceApplicationContext(), Duration.ZERO);
            context.getBean(ApplicationReadyListener.class).onApplicationEvent(event);
            return assertThat(capture.appender().list)
                    .singleElement()
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .actual();
        }
    }

    @Configuration
    static class PlainH2DataSourceConfig {

        @Bean
        DataSource plainDataSource() {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:plainpool;DB_CLOSE_DELAY=-1");
            return dataSource;
        }
    }

    @Configuration
    static class SecondaryDataSourceConfig {

        @Bean(defaultCandidate = false)
        DataSource secondaryDataSource() {
            HikariDataSource dataSource = new HikariDataSource();
            dataSource.setJdbcUrl("jdbc:h2:mem:lifecyclesecondary;DB_CLOSE_DELAY=-1");
            return dataSource;
        }
    }

    @Configuration
    static class StrayMetadataBeanConfig {

        @Bean
        DataSourceMetadata strayMetadata() {
            return new DataSourceMetadata(
                    "stray", "sa", List.of(), "app", DatabaseProduct.H2, Map.of(), "H2", "2", "H2 JDBC Driver");
        }
    }

    @Configuration
    static class BrokenDataSourceConfig {

        @Bean
        DataSource brokenDataSource() throws SQLException {
            DataSource dataSource = mock(DataSource.class);
            when(dataSource.getConnection()).thenThrow(new SQLException("db down"));
            return dataSource;
        }
    }
}
