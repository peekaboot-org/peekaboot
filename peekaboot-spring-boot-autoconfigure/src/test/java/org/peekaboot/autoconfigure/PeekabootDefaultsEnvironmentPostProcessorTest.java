package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.diagnostics.FailureAnalyzedException;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.mock.env.MockEnvironment;

class PeekabootDefaultsEnvironmentPostProcessorTest {

    /**
     * Real detection inspects the launch context (thread, classloader, stack),
     * which inside a JUnit run always reads "not local dev"; the override pins
     * the detection result so both branches are testable.
     */
    private PeekabootDefaultsEnvironmentPostProcessor postProcessor(boolean localDevelopment) {
        return postProcessor(
                localDevelopment ? LocalDevDetector.LaunchKind.LOCAL_DEV : LocalDevDetector.LaunchKind.DEPLOYMENT);
    }

    private PeekabootDefaultsEnvironmentPostProcessor postProcessor(LocalDevDetector.LaunchKind launchKind) {
        return new PeekabootDefaultsEnvironmentPostProcessor(Supplier::get) {
            @Override
            LocalDevDetector.LaunchKind launchKind() {
                return launchKind;
            }
        };
    }

    /** Tests exercise the capture and export nowhere, so only a deployment turns it off. */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"LOCAL_DEV, true", "TEST, true", "DEPLOYMENT, false"})
    void bindValueCaptureFollowsTheDeploymentDetection(LocalDevDetector.LaunchKind launchKind, boolean expected) {
        MockEnvironment environment = new MockEnvironment();
        postProcessor(launchKind).postProcessEnvironment(environment, servletApplication());
        assertThat(environment.getProperty("peekaboot.tracing.bind-parameters.enabled", Boolean.class))
                .isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} with {1}")
    @CsvSource({"DEPLOYMENT, true", "LOCAL_DEV, false"})
    void anExplicitBindValueSettingBeatsTheDetection(LocalDevDetector.LaunchKind launchKind, boolean explicit) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("peekaboot.tracing.bind-parameters.enabled", String.valueOf(explicit));
        postProcessor(launchKind).postProcessEnvironment(environment, servletApplication());
        assertThat(environment.getProperty("peekaboot.tracing.bind-parameters.enabled", Boolean.class))
                .isEqualTo(explicit);
    }

    /** Pinned rather than deduced from the test classpath: the defaults depend on the web type. */
    private static SpringApplication servletApplication() {
        return application(WebApplicationType.SERVLET);
    }

    private static SpringApplication application(WebApplicationType webApplicationType) {
        SpringApplication application = new SpringApplication();
        application.setWebApplicationType(webApplicationType);
        return application;
    }

    private static EnumerablePropertySource<?> detection(ConfigurableEnvironment environment) {
        return (EnumerablePropertySource<?>) environment
                .getPropertySources()
                .get(PeekabootDefaultsEnvironmentPostProcessor.DETECTION_PROPERTY_SOURCE_NAME);
    }

    private static void setIfGiven(MockEnvironment environment, String key, Boolean value) {
        if (value != null) {
            environment.setProperty(key, value.toString());
        }
    }

    static Stream<Arguments> everySwitchOnEveryLaunch() {
        return PeekabootPropertyKeys.BOOLEAN_SWITCHES.stream()
                .flatMap(key -> Stream.of(LocalDevDetector.LaunchKind.values())
                        .map(launchKind -> Arguments.of(key, launchKind)));
    }

    /** The seam for the failsFast tests on bundled files: what the post-processor finds under a bundled file's name. */
    private static PeekabootDefaultsEnvironmentPostProcessor postProcessorReading(
            Function<String, Resource> bundledDefaults) {
        return new PeekabootDefaultsEnvironmentPostProcessor(Supplier::get) {
            @Override
            LocalDevDetector.LaunchKind launchKind() {
                return LocalDevDetector.LaunchKind.DEPLOYMENT;
            }

            @Override
            Resource bundledDefaults(String resourceName) {
                return bundledDefaults.apply(resourceName);
            }
        };
    }

    /**
     * The four switches follow the launch detection unless set explicitly, and each on its
     * own: switching Peekaboot on deliberately outside a local run neither injects the toolbar
     * into every page, nor writes files into that host's home directory, nor starts serving
     * the error page there; switching it off locally leaves the other three where detection
     * put them. Rows three and four carry that guarantee for the error page, whose failure mode
     * is a shared deployment handing out stack traces: they force {@code peekaboot.enabled} in
     * each direction and pin that the error page ignores it. The last two rows pin the
     * error-page switch's own explicit override, in both directions.
     */
    @ParameterizedTest(name = "local={0} enabled={1} dev-toolbar={2} storage={3} error-page={4}")
    @CsvSource(
            nullValues = "-",
            value = {
                // local, explicit enabled, dev-toolbar, storage, error-page
                //   -> enabled, dev-toolbar, storage, error-page
                "true,  -,     -,     -,     -,     true,  true,  true,  true",
                "false, -,     -,     -,     -,     false, false, false, false",
                "false, true,  -,     -,     -,     true,  false, false, false",
                "true,  false, -,     -,     -,     false, true,  true,  true",
                "true,  -,     false, -,     -,     true,  false, true,  true",
                "false, -,     true,  -,     -,     false, true,  false, false",
                "true,  -,     -,     false, -,     true,  true,  false, true",
                "false, -,     -,     true,  -,     false, false, true,  false",
                "true,  -,     -,     -,     false, true,  true,  true,  false",
                "false, -,     -,     -,     true,  false, false, false, true"
            })
    void theSwitchesFollowDetectionUnlessSetExplicitly(
            boolean localDevelopment,
            Boolean enabled,
            Boolean devToolbar,
            Boolean storage,
            Boolean errorPage,
            boolean expectedEnabled,
            boolean expectedDevToolbar,
            boolean expectedStorage,
            boolean expectedErrorPage) {
        MockEnvironment environment = new MockEnvironment();
        setIfGiven(environment, "peekaboot.enabled", enabled);
        setIfGiven(environment, "peekaboot.dev-toolbar.enabled", devToolbar);
        setIfGiven(environment, "peekaboot.storage.enabled", storage);
        setIfGiven(environment, "peekaboot.error-page.enabled", errorPage);

        postProcessor(localDevelopment).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("peekaboot.enabled", Boolean.class)).isEqualTo(expectedEnabled);
        assertThat(environment.getProperty("peekaboot.dev-toolbar.enabled", Boolean.class))
                .isEqualTo(expectedDevToolbar);
        assertThat(environment.getProperty("peekaboot.storage.enabled", Boolean.class))
                .isEqualTo(expectedStorage);
        assertThat(environment.getProperty("peekaboot.error-page.enabled", Boolean.class))
                .isEqualTo(expectedErrorPage);
    }

    /** The observability defaults come and go with the resolved switch, not with the detection. */
    @ParameterizedTest(name = "local={0} enabled={1}")
    @CsvSource(
            nullValues = "-",
            value = {"true, -, true", "false, -, false", "false, true, true", "true, false, false"})
    void theObservabilityDefaultsFollowTheResolvedEnabledSwitch(
            boolean localDevelopment, Boolean enabled, boolean expectDefaults) {
        MockEnvironment environment = new MockEnvironment();
        setIfGiven(environment, "peekaboot.enabled", enabled);

        postProcessor(localDevelopment).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getPropertySources().contains("peekabootDefaults"))
                .isEqualTo(expectDefaults);
        assertThat(environment.getProperty("management.tracing.sampling.probability") != null)
                .isEqualTo(expectDefaults);
    }

    /** The starter's JDBC instrumentation exists for the Queries tab, so it follows the resolved switch. */
    @ParameterizedTest(name = "local={0} enabled={1}")
    @CsvSource(
            nullValues = "-",
            value = {"true, -, -", "false, -, false", "false, true, -", "true, false, false"})
    void queryCaptureIsSwitchedOffWhilePeekabootIsOff(boolean localDevelopment, Boolean enabled, String expected) {
        MockEnvironment environment = new MockEnvironment();
        setIfGiven(environment, "peekaboot.enabled", enabled);

        postProcessor(localDevelopment).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("jdbc.datasource-proxy.enabled")).isEqualTo(expected);
    }

    /** datasource-micrometer's SPRING_PROXY builds a Spring proxy per JDBC object, so Peekaboot asks for plain JDK ones. */
    @ParameterizedTest(name = "local={0} enabled={1}")
    @CsvSource(
            nullValues = "-",
            value = {"true, -, PROXY", "false, -, -", "false, true, PROXY", "true, false, -"})
    void theJdbcObjectsGetAPlainJdkProxyWhilePeekabootIsOn(boolean localDevelopment, Boolean enabled, String expected) {
        MockEnvironment environment = new MockEnvironment();
        setIfGiven(environment, "peekaboot.enabled", enabled);

        postProcessor(localDevelopment).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("jdbc.datasource-proxy.type")).isEqualTo(expected);
    }

    @Test
    void anApplicationCanKeepTheSpringJdbcProxy() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("jdbc.datasource-proxy.type", "SPRING_PROXY");

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("jdbc.datasource-proxy.type")).isEqualTo("SPRING_PROXY");
    }

    /** The boundary is deliberate: the plain JDK proxy comes with the servlet defaults only. */
    @ParameterizedTest
    @EnumSource(
            value = WebApplicationType.class,
            names = {"REACTIVE", "NONE"})
    void anEnabledNonServletApplicationKeepsTheSpringJdbcProxyDefault(WebApplicationType webApplicationType) {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, application(webApplicationType));

        assertThat(environment.getProperty("jdbc.datasource-proxy.type")).isNull();
    }

    @Test
    void anApplicationCanKeepQueryCaptureOnWhilePeekabootIsOff() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("jdbc.datasource-proxy.enabled", "true");

        postProcessor(false).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("jdbc.datasource-proxy.enabled")).isEqualTo("true");
    }

    @Test
    void disablesOtlpMetricsExportWhenPeekabootEnabled() {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.otlp.metrics.export.enabled"))
                .isEqualTo("false");
    }

    @Test
    void disablesOtlpMetricsExportEvenWhenPeekabootDisabled() {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(false).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.otlp.metrics.export.enabled"))
                .isEqualTo("false");
    }

    @Test
    void appPropertiesCanReenableOtlpMetricsExport() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("management.otlp.metrics.export.enabled", "true");

        postProcessor(false).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.otlp.metrics.export.enabled"))
                .isEqualTo("true");
    }

    @Test
    void loadsDefaultProperties() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.tracing.sampling.probability"))
                .isEqualTo("1.0");
    }

    /**
     * Peekaboot reads no Logbook output and no datasource-proxy log lines (query text comes
     * from span tags), so it configures neither library; and it does not restate Spring's
     * own defaults. Only what the dashboard consumes is defaulted.
     */
    @Test
    void configuresNoThirdPartyLoggingAndRestatesNoSpringDefault() {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("spring.jpa.properties[hibernate.generate_statistics]"))
                .isEqualTo("true");
        assertThat(environment.getProperty("decorator.datasource.datasource-proxy.format-sql"))
                .isNull();
        assertThat(environment.getProperty("decorator.datasource.datasource-proxy.query.log-level"))
                .isNull();
        assertThat(environment.getProperty("logbook.format.style")).isNull();
        assertThat(environment.getProperty("logbook.strategy")).isNull();
        assertThat(environment.getProperty("management.info.git.enabled")).isNull();
    }

    /**
     * The dashboard reads health through the HealthEndpoint bean, which always carries the
     * components, so Peekaboot has no reason to widen the application's own public
     * /actuator/health - Spring's default (aggregate status only) stays in force.
     */
    @Test
    void leavesTheHostsHealthShowDetailsAlone() {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.endpoint.health.show-details"))
                .isNull();
    }

    /**
     * The dashboard, its filters and the trace store are servlet-only, so a WebFlux or
     * non-web application launched locally has nothing that would read the observability
     * defaults - Hibernate statistics, full sampling and the observation annotations would
     * only cost. Detection (the activation switches, storage) and the no-push default
     * still apply: they gate the lifecycle and storage beans, which are not
     * servlet-bound.
     */
    @Test
    void skipsTheObservabilityDefaultsForAReactiveApplication() {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, application(WebApplicationType.REACTIVE));

        assertThat(environment.getProperty("peekaboot.enabled", Boolean.class)).isTrue();
        assertThat(environment.getProperty("peekaboot.storage.enabled", Boolean.class))
                .isTrue();
        assertThat(environment.getProperty("management.otlp.metrics.export.enabled"))
                .isEqualTo("false");
        assertThat(environment.getPropertySources().contains("peekabootDefaults"))
                .isFalse();
        assertThat(environment.getProperty("management.tracing.sampling.probability"))
                .isNull();
        assertThat(environment.getPropertySources().contains("peekabootDevToolbarDefaults"))
                .isFalse();
        assertThat(environment.getProperty("management.opentelemetry.tracing.export.schedule-delay"))
                .isNull();
    }

    @Test
    void skipsTheObservabilityDefaultsForANonWebApplication() {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, application(WebApplicationType.NONE));

        assertThat(environment.getProperty("peekaboot.enabled", Boolean.class)).isTrue();
        assertThat(environment.getPropertySources().contains("peekabootDefaults"))
                .isFalse();
        assertThat(environment.getPropertySources().contains("peekabootDevToolbarDefaults"))
                .isFalse();
    }

    /**
     * Peekaboot reads {@code env} and {@code configprops} through endpoints it constructs
     * itself (see {@code ActuatorSourcesAutoConfiguration}), so it has no reason to decide
     * value visibility for the application's own actuator - and must not, on a local run
     * or anywhere else.
     */
    @Test
    void leavesActuatorValueVisibilityEntirelyToTheApplication() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(detection(environment).getPropertyNames())
                .containsExactlyInAnyOrder(
                        PeekabootPropertyKeys.ENABLED,
                        PeekabootPropertyKeys.DEV_TOOLBAR_ENABLED,
                        PeekabootPropertyKeys.STORAGE_ENABLED,
                        PeekabootPropertyKeys.SECURITY_ENABLED,
                        PeekabootPropertyKeys.ERROR_PAGE_ENABLED,
                        PeekabootPropertyKeys.SQL_STUDIO_ENABLED,
                        PeekabootPropertyKeys.TRACING_BIND_PARAMETERS_ENABLED);
        assertThat(environment.getProperty("management.endpoint.env.show-values"))
                .isNull();
        assertThat(environment.getProperty("management.endpoint.configprops.show-values"))
                .isNull();
    }

    /**
     * A switch nothing sets reads as what the detection put in the environment or as its entry
     * in {@code UNSET_SWITCH_DEFAULTS}. A switch in both has two answers, one in neither has none.
     */
    @ParameterizedTest
    @EnumSource(LocalDevDetector.LaunchKind.class)
    void theDetectionAndTheUnsetDefaultsCoverEverySwitchExactlyOnce(LocalDevDetector.LaunchKind launchKind) {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(launchKind).postProcessEnvironment(environment, servletApplication());

        List<String> detected = List.of(detection(environment).getPropertyNames());
        Set<String> defaultedWhenUnset = PeekabootPropertyKeys.UNSET_SWITCH_DEFAULTS.keySet();
        assertThat(detected).doesNotContainAnyElementsOf(defaultedWhenUnset);
        assertThat(Stream.concat(detected.stream(), defaultedWhenUnset.stream()))
                .containsExactlyInAnyOrderElementsOf(PeekabootPropertyKeys.BOOLEAN_SWITCHES);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "LOCAL_DEV, true,  true,  true,  true,  false, true,  true",
        "DEPLOYMENT, false, false, false, false, true,  false, false",
        "TEST,       false, false, false, false, false, true,  false"
    })
    void eachDetectedSwitchTakesItsLaunchKindsValue(
            LocalDevDetector.LaunchKind launchKind,
            boolean enabled,
            boolean devToolbar,
            boolean storage,
            boolean errorPage,
            boolean security,
            boolean bindParameters,
            boolean sqlStudio) {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(launchKind).postProcessEnvironment(environment, servletApplication());

        assertThat(Map.of(
                        PeekabootPropertyKeys.ENABLED, enabled,
                        PeekabootPropertyKeys.DEV_TOOLBAR_ENABLED, devToolbar,
                        PeekabootPropertyKeys.STORAGE_ENABLED, storage,
                        PeekabootPropertyKeys.ERROR_PAGE_ENABLED, errorPage,
                        PeekabootPropertyKeys.SECURITY_ENABLED, security,
                        PeekabootPropertyKeys.TRACING_BIND_PARAMETERS_ENABLED, bindParameters,
                        PeekabootPropertyKeys.SQL_STUDIO_ENABLED, sqlStudio))
                .allSatisfy((key, expected) -> assertThat(environment.getProperty(key, Boolean.class))
                        .as(key)
                        .isEqualTo(expected));
    }

    /** compose leaves PEEKABOOT_SECURITY_ENABLED= blank for an unset variable; a deployment must still be guarded. */
    @Test
    void aBlankDetectedSwitchReadsItsLaunchKindsValue() {
        MockEnvironment environment = new MockEnvironment();
        environment
                .getPropertySources()
                .addFirst(new SystemEnvironmentPropertySource(
                        "systemEnvironment", Map.of("PEEKABOOT_SECURITY_ENABLED", "")));

        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty(PeekabootPropertyKeys.SECURITY_ENABLED))
                .isEqualToIgnoringCase("true");
    }

    @ParameterizedTest
    @CsvSource({
        "LOCAL_DEV, peekaboot-detected-local-dev.yml",
        "TEST, peekaboot-detected-test.yml",
        "DEPLOYMENT, peekaboot-detected-deployment.yml"
    })
    void eachLaunchKindHasItsOwnDetectionFile(LocalDevDetector.LaunchKind launchKind, String resource) {
        assertThat(PeekabootDefaultsEnvironmentPostProcessor.detectionResource(launchKind))
                .isEqualTo(resource);
    }

    @Test
    void failsFastWhenTheLaunchKindsDetectionFileIsMissing() {
        PeekabootDefaultsEnvironmentPostProcessor postProcessor =
                postProcessorReading(resourceName -> resourceName.startsWith("peekaboot-detected-")
                        ? new ClassPathResource("filtered-out/" + resourceName)
                        : new ClassPathResource(resourceName));

        assertThatThrownBy(() -> postProcessor.postProcessEnvironment(new MockEnvironment(), servletApplication()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("peekaboot-detected-deployment.yml");
    }

    @Test
    void failsFastWhenTheLaunchKindsDetectionFileIsEmpty() {
        PeekabootDefaultsEnvironmentPostProcessor postProcessor =
                postProcessorReading(resourceName -> resourceName.startsWith("peekaboot-detected-")
                        ? new ByteArrayResource(new byte[0])
                        : new ClassPathResource(resourceName));

        assertThatThrownBy(() -> postProcessor.postProcessEnvironment(new MockEnvironment(), servletApplication()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("peekaboot-detected-deployment.yml");
    }

    @Test
    void securityIsEnabledByDefaultOnADeploymentLaunch() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("peekaboot.security.enabled", Boolean.class))
                .isTrue();
    }

    @Test
    void securityIsOffByDefaultOnALocalDevLaunch() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(LocalDevDetector.LaunchKind.LOCAL_DEV).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("peekaboot.security.enabled", Boolean.class))
                .isFalse();
    }

    /** Without this a @SpringBootTest in a consumer's build would start getting 401s. */
    @Test
    void securityIsOffByDefaultOnATestLaunch() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(LocalDevDetector.LaunchKind.TEST).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("peekaboot.security.enabled", Boolean.class))
                .isFalse();
    }

    @Test
    void anExplicitSecuritySettingBeatsTheDetectedDefault() {
        ConfigurableEnvironment environment = new MockEnvironment();
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource("appProperties", Map.of("peekaboot.security.enabled", "false")));

        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("peekaboot.security.enabled", Boolean.class))
                .isFalse();
        assertThat(environment
                        .getPropertySources()
                        .get(PeekabootDefaultsEnvironmentPostProcessor.DETECTION_PROPERTY_SOURCE_NAME)
                        .getProperty("peekaboot.security.enabled"))
                .isEqualTo(true);
        // unlike the switch above, the launch is never overridden - PeekabootSecurityAutoConfiguration
        // reads it to tell this exact case (an explicit false on a real deployment) from a local
        // or test launch, which the resolved peekaboot.security.enabled alone cannot answer
        assertThat(DetectedLaunch.in(environment)).contains(LocalDevDetector.LaunchKind.DEPLOYMENT);
    }

    /**
     * The detection source's own name disappears once Boot's {@code defaultProperties} already
     * exists (see {@link #foldsItsDefaultsUnderneathTheApplicationsDefaultProperties}) - the
     * deployment signal has to survive that fold regardless, so it travels in a source of its
     * own, which {@code PeekabootSecurityAutoConfiguration} reads off the {@code Environment}.
     */
    @Test
    void theDetectedDeploymentSignalSurvivesTheFoldIntoDefaultProperties() {
        ConfigurableEnvironment environment = new MockEnvironment();
        environment
                .getPropertySources()
                .addLast(new DefaultPropertiesPropertySource(Map.of("peekaboot.security.enabled", "false")));

        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(environment, servletApplication());

        assertThat(environment
                        .getPropertySources()
                        .contains(PeekabootDefaultsEnvironmentPostProcessor.DETECTION_PROPERTY_SOURCE_NAME))
                .isFalse();
        assertThat(environment.getProperty("peekaboot.security.enabled", Boolean.class))
                .isFalse();
        assertThat(DetectedLaunch.in(environment)).contains(LocalDevDetector.LaunchKind.DEPLOYMENT);
    }

    /** The launch travels where no property reaches, so configuration can neither hide a deployment nor fake one. */
    @Test
    void aPropertyCannotClaimOrDenyADeployment() {
        MockEnvironment denying = new MockEnvironment().withProperty("peekaboot.security.deployment-detected", "false");
        MockEnvironment claiming = new MockEnvironment().withProperty("peekaboot.security.deployment-detected", "true");

        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(denying, servletApplication());
        postProcessor(LocalDevDetector.LaunchKind.LOCAL_DEV).postProcessEnvironment(claiming, servletApplication());

        assertThat(DetectedLaunch.in(denying)).contains(LocalDevDetector.LaunchKind.DEPLOYMENT);
        assertThat(DetectedLaunch.in(claiming)).contains(LocalDevDetector.LaunchKind.LOCAL_DEV);
    }

    /**
     * The source reaches every host that carries the starter, Peekaboot on or off. A source Boot's
     * binder asks, and that cannot list its names, makes every bind walk its nested beans.
     */
    @ParameterizedTest
    @EnumSource(LocalDevDetector.LaunchKind.class)
    void theBinderNeverAsksTheLaunchSource(LocalDevDetector.LaunchKind launchKind) {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(launchKind).postProcessEnvironment(environment, servletApplication());

        assertThat(ConfigurationPropertySources.from(environment.getPropertySources()))
                .extracting(ConfigurationPropertySource::getUnderlyingSource)
                .isNotEmpty()
                .doesNotHaveAnyElementsOfTypes(DetectedLaunch.class);
        assertThat(DetectedLaunch.in(environment)).contains(launchKind);
    }

    /**
     * The page shows an application's internals, so it follows the local-run detection, not
     * peekaboot.enabled.
     */
    @Test
    void theErrorPageIsEnabledByDefaultOnALocalRun() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(LocalDevDetector.LaunchKind.LOCAL_DEV).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty(PeekabootPropertyKeys.ERROR_PAGE_ENABLED, Boolean.class))
                .isTrue();
    }

    @Test
    void theErrorPageIsDisabledByDefaultOnADeploymentLaunch() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty(PeekabootPropertyKeys.ERROR_PAGE_ENABLED, Boolean.class))
                .isFalse();
    }

    /**
     * Forcing Peekaboot on in a shared environment must not start serving stack traces
     * there.
     */
    @Test
    void anExplicitErrorPageSettingBeatsTheDetectedDefault() {
        ConfigurableEnvironment environment = new MockEnvironment();
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "appProperties", Map.of(PeekabootPropertyKeys.ERROR_PAGE_ENABLED, "true")));

        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty(PeekabootPropertyKeys.ERROR_PAGE_ENABLED, Boolean.class))
                .isTrue();
    }

    /** Folding is presentation only, so it keeps its static default on every launch. */
    @ParameterizedTest
    @EnumSource(LocalDevDetector.LaunchKind.class)
    void leavesFoldingToItsStaticDefault(LocalDevDetector.LaunchKind launchKind) {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(launchKind).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("peekaboot.stack-trace.fold")).isNull();
    }

    /**
     * spring.web.error.include-* feed DefaultErrorAttributes for every consumer - the
     * application's own error page and the JSON body an API client receives. Peekaboot's page
     * builds its own ErrorAttributeOptions per render instead, so setting one of these globally
     * would change what the application renders and could put a stack trace in a production
     * response. No Peekaboot property source may carry one, under any switch.
     */
    @Test
    void contributesNoSpringWebErrorProperty() {
        MockEnvironment environment = new MockEnvironment();
        postProcessor(LocalDevDetector.LaunchKind.LOCAL_DEV).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getPropertySources())
                .filteredOn(source -> source.getName().startsWith("peekaboot"))
                .extracting(PropertySource::getName)
                .contains(
                        "peekabootDetection",
                        "peekabootNoPushDefaults",
                        "peekabootDefaults",
                        "peekabootDevToolbarDefaults");
        assertThat(environment.getPropertySources())
                .filteredOn(source -> source.getName().startsWith("peekaboot"))
                // the launch source answers no property at all
                .filteredOn(source -> !(source instanceof DetectedLaunch))
                .allSatisfy(source -> assertThat(((EnumerablePropertySource<?>) source).getPropertyNames())
                        .noneMatch(name -> name.startsWith("spring.web.error")));
    }

    /** /actuator/info is the application's: Peekaboot builds the contributors it reads. */
    @ParameterizedTest
    @EnumSource(LocalDevDetector.LaunchKind.class)
    void contributesNoManagementInfoProperty(LocalDevDetector.LaunchKind launchKind) {
        MockEnvironment environment = new MockEnvironment();
        postProcessor(launchKind).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getPropertySources())
                .filteredOn(source -> source.getName().startsWith("peekaboot"))
                // the launch source answers no property at all
                .filteredOn(source -> !(source instanceof DetectedLaunch))
                .allSatisfy(source -> assertThat(((EnumerablePropertySource<?>) source).getPropertyNames())
                        .noneMatch(name -> name.startsWith("management.info")));
    }

    @Test
    void appPropertiesOverrideDefaults() {
        ConfigurableEnvironment environment = new MockEnvironment();
        MapPropertySource appProperties =
                new MapPropertySource("appProperties", Map.of("management.tracing.sampling.probability", "0.5"));
        environment.getPropertySources().addFirst(appProperties);

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.tracing.sampling.probability"))
                .isEqualTo("0.5");
    }

    @Test
    void defaultsHaveLowestPrecedence() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getPropertySources().stream().map(PropertySource::getName))
                .endsWith(
                        "peekabootDetection",
                        "peekabootNoPushDefaults",
                        "peekabootDefaults",
                        "peekabootDevToolbarDefaults");
    }

    @Test
    void theOffDefaultsHaveLowestPrecedence() {
        ConfigurableEnvironment environment = new MockEnvironment();

        postProcessor(false).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getPropertySources().stream().map(PropertySource::getName))
                .endsWith("peekabootDetection", "peekabootNoPushDefaults", "peekabootOffDefaults");
    }

    /**
     * Boot keeps {@code defaultProperties} the last source whatever a post-processor appends
     * after it, so Peekaboot's entries have to go inside that source - underneath the
     * application's own, which keep winning on overlap.
     */
    @Test
    void foldsItsDefaultsUnderneathTheApplicationsDefaultProperties() {
        ConfigurableEnvironment environment = new MockEnvironment();
        environment
                .getPropertySources()
                .addLast(new DefaultPropertiesPropertySource(Map.of("peekaboot.enabled", "false")));

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getPropertySources().stream().map(PropertySource::getName))
                .endsWith(DefaultPropertiesPropertySource.NAME);
        assertThat(environment.getProperty("peekaboot.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("peekaboot.storage.enabled", Boolean.class))
                .isTrue();
        assertThat(environment.getProperty("management.otlp.metrics.export.enabled"))
                .isEqualTo("false");
    }

    /**
     * An application that keeps spring-webmvc on the classpath but opts out of the web server
     * in its properties is still deduced SERVLET when the post-processors run; the property
     * decides, as it does for the auto-configurations.
     */
    @Test
    void honoursAnExplicitNonWebTypeOverTheDeducedOne() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("spring.main.web-application-type", "none");

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("peekaboot.enabled", Boolean.class)).isTrue();
        assertThat(environment.getPropertySources().contains("peekabootDefaults"))
                .isFalse();
        assertThat(environment.getProperty("management.endpoint.env.show-values"))
                .isNull();
    }

    @Test
    void shortensTheSpanExportDelayWhenTheToolbarIsOn() {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.opentelemetry.tracing.export.schedule-delay"))
                .isEqualTo("200ms");
    }

    @Test
    void leavesTheSpanExportDelayAloneWhenTheToolbarIsOff() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("peekaboot.dev-toolbar.enabled", "false");

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.opentelemetry.tracing.export.schedule-delay"))
                .isNull();
        assertThat(environment.getPropertySources().contains("peekabootDevToolbarDefaults"))
                .isFalse();
    }

    @Test
    void leavesTheSpanExportDelayAloneWhenPeekabootIsDisabled() {
        MockEnvironment environment = new MockEnvironment();

        postProcessor(false).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.opentelemetry.tracing.export.schedule-delay"))
                .isNull();
    }

    /**
     * Peekaboot's own defaults are skipped entirely once {@code peekaboot.enabled} resolves
     * false, before the dev-toolbar branch is ever reached - so an explicit
     * {@code peekaboot.dev-toolbar.enabled=true} does not decide this "regardless of
     * peekaboot.enabled"; it never gets read at all here.
     */
    @Test
    void leavesTheSpanExportDelayAloneWhenPeekabootIsDisabledEvenWithDevToolbarExplicitlyOn() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("peekaboot.enabled", "false");
        environment.setProperty("peekaboot.dev-toolbar.enabled", "true");

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.opentelemetry.tracing.export.schedule-delay"))
                .isNull();
        assertThat(environment.getPropertySources().contains("peekabootDevToolbarDefaults"))
                .isFalse();
    }

    /**
     * A bundled file can only be missing when a consumer's shade or repackage step filtered
     * it out. For the no-push defaults that would silently start pushing telemetry to
     * localhost, the one thing the file exists to prevent, so a warning is the wrong answer.
     */
    @Test
    void failsFastWhenABundledDefaultsFileIsMissing() {
        PeekabootDefaultsEnvironmentPostProcessor postProcessor =
                postProcessorReading(resourceName -> "peekaboot-no-push-defaults.yml".equals(resourceName)
                        ? new ClassPathResource("filtered-out/" + resourceName)
                        : new ClassPathResource(resourceName));

        assertThatThrownBy(() -> postProcessor.postProcessEnvironment(new MockEnvironment(), servletApplication()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("peekaboot-no-push-defaults.yml");
    }

    @Test
    void failsFastWhenABundledDefaultsFileIsEmpty() {
        PeekabootDefaultsEnvironmentPostProcessor postProcessor =
                postProcessorReading(resourceName -> "peekaboot-no-push-defaults.yml".equals(resourceName)
                        ? new ByteArrayResource(new byte[0])
                        : new ClassPathResource(resourceName));

        assertThatThrownBy(() -> postProcessor.postProcessEnvironment(new MockEnvironment(), servletApplication()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("peekaboot-no-push-defaults.yml");
    }

    /**
     * The detection reads {@code peekaboot.enabled} through the conversion service, which takes
     * {@code yes} as true, while every auto-configuration's condition takes it as off. Refusing
     * the value before that read keeps the two from disagreeing about whether Peekaboot is on.
     */
    @Test
    void refusesASwitchValueTheConditionsWouldReadDifferently() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty(PeekabootPropertyKeys.ENABLED, "yes");

        assertThatThrownBy(() -> postProcessor(false).postProcessEnvironment(environment, servletApplication()))
                .isInstanceOf(FailureAnalyzedException.class)
                .hasMessageContaining("peekaboot.enabled = 'yes'");
        assertThat(environment.getPropertySources().contains("peekabootDefaults"))
                .isFalse();
    }

    /** Every switch has a reading once its blank is set aside, whichever launch detected what. */
    @ParameterizedTest(name = "{0}='''' on {1}")
    @MethodSource("everySwitchOnEveryLaunch")
    void readsABlankSwitchAsABoolean(String key, LocalDevDetector.LaunchKind launchKind) {
        MockEnvironment environment = new MockEnvironment().withProperty(key, "");

        postProcessor(launchKind).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty(key)).matches("(?i)true|false");
    }

    /** compose leaves PEEKABOOT_ENABLED= for an unset variable; a local run still turns Peekaboot on. */
    @Test
    void aBlankMasterSwitchFollowsTheLaunchContext() {
        MockEnvironment localDev = new MockEnvironment().withProperty(PeekabootPropertyKeys.ENABLED, "");
        MockEnvironment deployment = new MockEnvironment().withProperty(PeekabootPropertyKeys.ENABLED, "");

        postProcessor(LocalDevDetector.LaunchKind.LOCAL_DEV).postProcessEnvironment(localDev, servletApplication());
        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(deployment, servletApplication());

        assertThat(localDev.getProperty(PeekabootPropertyKeys.ENABLED)).isEqualToIgnoringCase("true");
        assertThat(localDev.getPropertySources().contains("peekabootDefaults")).isTrue();
        assertThat(deployment.getProperty(PeekabootPropertyKeys.ENABLED)).isEqualToIgnoringCase("false");
    }

    /** The value a blank gives way to is checked like any other, so a yes beneath still stops startup. */
    @Test
    void refusesAnAmbiguousValueBeneathABlank() {
        MockEnvironment environment = new MockEnvironment().withProperty(PeekabootPropertyKeys.ENABLED, "");
        environment
                .getPropertySources()
                .addLast(new MapPropertySource("applicationYml", Map.of(PeekabootPropertyKeys.ENABLED, "yes")));

        assertThatThrownBy(() -> postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT)
                        .postProcessEnvironment(environment, servletApplication()))
                .isInstanceOf(FailureAnalyzedException.class)
                .hasMessageContaining("peekaboot.enabled = 'yes'");
    }

    /** storage.enabled binds to a primitive boolean too; a blank reads as its detected value. */
    @Test
    void readsABlankDetectedKeyAsItsDetectedValue() {
        MockEnvironment environment = new MockEnvironment().withProperty(PeekabootPropertyKeys.STORAGE_ENABLED, "");

        postProcessor(LocalDevDetector.LaunchKind.LOCAL_DEV).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty(PeekabootPropertyKeys.STORAGE_ENABLED))
                .isEqualToIgnoringCase("true");
    }

    /** An application's own defaultProperties blank leaves nothing beneath; the detection still decides. */
    @Test
    void aBlankInTheApplicationsDefaultPropertiesFallsBackToTheDetection() {
        MockEnvironment environment = new MockEnvironment();
        environment
                .getPropertySources()
                .addLast(new DefaultPropertiesPropertySource(Map.of(PeekabootPropertyKeys.ENABLED, "")));

        postProcessor(LocalDevDetector.LaunchKind.LOCAL_DEV).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty(PeekabootPropertyKeys.ENABLED)).isEqualToIgnoringCase("true");
    }

    /** An application.yml value beneath the blank wins, exactly as if the variable were unset. */
    @Test
    void aValueBeneathTheBlankWins() {
        MockEnvironment environment = new MockEnvironment().withProperty(PeekabootPropertyKeys.ENABLED, "");
        environment
                .getPropertySources()
                .addLast(new MapPropertySource("applicationYml", Map.of(PeekabootPropertyKeys.ENABLED, "true")));

        postProcessor(LocalDevDetector.LaunchKind.DEPLOYMENT).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty(PeekabootPropertyKeys.ENABLED)).isEqualTo("true");
        assertThat(environment.getPropertySources().contains("peekabootDefaults"))
                .isTrue();
    }

    @Test
    void appPropertiesOverrideTheShortenedSpanExportDelay() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("management.opentelemetry.tracing.export.schedule-delay", "1s");

        postProcessor(true).postProcessEnvironment(environment, servletApplication());

        assertThat(environment.getProperty("management.opentelemetry.tracing.export.schedule-delay"))
                .isEqualTo("1s");
    }
}
