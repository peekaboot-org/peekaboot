package org.peekaboot.autoconfigure;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

/**
 * Derives the defaults for {@code peekaboot.enabled}, {@code peekaboot.dev-toolbar.enabled},
 * {@code peekaboot.storage.enabled} and {@code peekaboot.error-page.enabled} from the launch
 * context (on only when running locally in an IDE or via spring-boot:run/bootRun). Two more
 * switches read {@link LocalDevDetector.LaunchKind#DEPLOYMENT} instead. {@code peekaboot.security.enabled}
 * is on only for a deployment, so a consumer's own {@code @SpringBootTest} is not made to start
 * authenticating against a dashboard it never armed. {@code peekaboot.tracing.bind-parameters.enabled}
 * is the inverse, off only for a deployment, because bind values leave the process with any trace export.
 * A test exercises the capture and exports nowhere. Peekaboot's defaults apply at the lowest precedence, so
 * any application property wins - {@code SpringApplication.setDefaultProperties} included. An
 * explicit setting for any of the six always overrides the detection. The launch itself
 * travels in {@link DetectedLaunch}, which no setting reaches.
 *
 * <p>All defaults live in yml resources. {@code peekaboot-no-push-defaults.yml} is applied
 * unconditionally, so the starter never pushes telemetry anywhere unless the application
 * explicitly opts in. {@code peekaboot-off-defaults.yml} applies only while Peekaboot resolves
 * disabled and keeps the starter's datasource-micrometer from wrapping the application's
 * DataSources. The observability defaults in {@code peekaboot-defaults.yml} apply only
 * when Peekaboot resolves enabled in a servlet web application - everything that would read
 * them (the dashboard, the filters, the trace store) is servlet-only.
 * {@code peekaboot-dev-toolbar-defaults.yml} applies only when the dev toolbar resolves on;
 * it shortens the span export delay so a trace is readable while the developer is still
 * looking at the page.
 */
public class PeekabootDefaultsEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /**
     * The property source carrying the launch-context defaults - present under this name only
     * when the application has not already called {@code SpringApplication.setDefaultProperties}
     * or {@code SpringApplicationBuilder.properties}; otherwise these entries are folded into
     * Boot's own {@code defaultProperties} source instead and this name never appears. A signal
     * that must survive regardless of which branch ran needs a source of its own, not this
     * source's name - see {@link DetectedLaunch}.
     */
    static final String DETECTION_PROPERTY_SOURCE_NAME = "peekabootDetection";

    private static final String PROPERTY_SOURCE_NAME = "peekabootDefaults";
    private static final String NO_PUSH_PROPERTY_SOURCE_NAME = "peekabootNoPushDefaults";
    private static final String OFF_PROPERTY_SOURCE_NAME = "peekabootOffDefaults";
    private static final String DEV_TOOLBAR_PROPERTY_SOURCE_NAME = "peekabootDevToolbarDefaults";
    private static final String WEB_APPLICATION_TYPE_PROPERTY = "spring.main.web-application-type";
    private static final String DEFAULTS_RESOURCE = "peekaboot-defaults.yml";
    private static final String NO_PUSH_DEFAULTS_RESOURCE = "peekaboot-no-push-defaults.yml";
    private static final String OFF_DEFAULTS_RESOURCE = "peekaboot-off-defaults.yml";
    private static final String DEV_TOOLBAR_DEFAULTS_RESOURCE = "peekaboot-dev-toolbar-defaults.yml";

    // ProperLogger: deliberately an instance field - post-processors run before the
    // logging system is initialized, so Spring Boot hands each instance a DeferredLog
    @SuppressWarnings("PMD.ProperLogger")
    private final Log log;

    public PeekabootDefaultsEnvironmentPostProcessor(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(PeekabootDefaultsEnvironmentPostProcessor.class);
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        LocalDevDetector.LaunchKind launchKind = launchKind();
        boolean localDevelopment = launchKind == LocalDevDetector.LaunchKind.LOCAL_DEV;
        boolean servlet = webApplicationType(environment, application) == WebApplicationType.SERVLET;
        boolean deploymentLaunch = launchKind == LocalDevDetector.LaunchKind.DEPLOYMENT;

        // The toolbar, persistence and error page follow the launch context rather than
        // peekaboot.enabled, so switching Peekaboot on deliberately in a shared environment
        // neither injects a toolbar into every page, nor writes files into that host's home
        // directory, nor starts serving stack traces there.
        Map<String, Object> detected = new HashMap<>();
        detected.put(PeekabootPropertyKeys.ENABLED, localDevelopment);
        detected.put(PeekabootPropertyKeys.DEV_TOOLBAR_ENABLED, localDevelopment);
        detected.put(PeekabootPropertyKeys.STORAGE_ENABLED, localDevelopment);
        detected.put(PeekabootPropertyKeys.ERROR_PAGE_ENABLED, localDevelopment);
        // Security follows the deployment launch rather than localDevelopment: a test is
        // neither, and a consumer's @SpringBootTest must not start being challenged.
        detected.put(PeekabootPropertyKeys.SECURITY_ENABLED, deploymentLaunch);
        // Bind values leave the process with any trace export, and a test exercises the capture.
        detected.put(PeekabootPropertyKeys.TRACING_BIND_PARAMETERS_ENABLED, !deploymentLaunch);
        contribute(environment, new MapPropertySource(DETECTION_PROPERTY_SOURCE_NAME, detected));
        // It answers no property, so first gives it no precedence and leaves the defaults the last sources.
        environment.getPropertySources().addFirst(new DetectedLaunch(launchKind));
        // After the detected defaults, which a blank detected switch falls back to.
        BooleanSwitches.treatBlanksAsUnset(environment, detected);
        // After the blanks give way, so a yes beneath one is checked too, and before the read of
        // peekaboot.enabled below, whose conversion would take yes for true.
        BooleanSwitches.requireUnambiguous(environment);
        boolean enabled = environment.getProperty(PeekabootPropertyKeys.ENABLED, Boolean.class, localDevelopment);
        log.debug("Local development " + (localDevelopment ? "detected" : "not detected") + " - peekaboot, the"
                + " dev toolbar, storage and error page "
                + (localDevelopment ? "enabled" : "disabled")
                + " by default, security " + (deploymentLaunch ? "enabled" : "disabled")
                + " by default, SQL bind values " + (deploymentLaunch ? "disabled" : "enabled") + " by default");

        applyDefaults(environment, NO_PUSH_PROPERTY_SOURCE_NAME, NO_PUSH_DEFAULTS_RESOURCE);

        if (!enabled) {
            log.debug("Peekaboot is disabled - skipping peekaboot defaults");
            applyDefaults(environment, OFF_PROPERTY_SOURCE_NAME, OFF_DEFAULTS_RESOURCE);
            return;
        }

        if (!servlet) {
            log.debug("Not a servlet web application - skipping peekaboot defaults");
            return;
        }

        applyDefaults(environment, PROPERTY_SOURCE_NAME, DEFAULTS_RESOURCE);

        // Read back rather than reusing localDevelopment: an application that sets
        // peekaboot.dev-toolbar.enabled explicitly, in either direction, decides this.
        if (!environment.getProperty(PeekabootPropertyKeys.DEV_TOOLBAR_ENABLED, Boolean.class, false)) {
            log.debug("Dev toolbar is off - skipping peekaboot dev toolbar defaults");
            return;
        }

        applyDefaults(environment, DEV_TOOLBAR_PROPERTY_SOURCE_NAME, DEV_TOOLBAR_DEFAULTS_RESOURCE);
    }

    /** Overridable for tests: real detection reads the launch context of the current thread. */
    LocalDevDetector.LaunchKind launchKind() {
        return LocalDevDetector.launchKind(Thread.currentThread());
    }

    /**
     * Boot binds {@code spring.main.*} onto the application only after the post-processors
     * have run, so the deduced type is all the application object knows at this point.
     */
    private static WebApplicationType webApplicationType(
            ConfigurableEnvironment environment, SpringApplication application) {
        return Binder.get(environment)
                .bind(WEB_APPLICATION_TYPE_PROPERTY, WebApplicationType.class)
                .orElse(application.getWebApplicationType());
    }

    /** Overridable for tests: the bundled file of that name. */
    Resource bundledDefaults(String resourceName) {
        return new ClassPathResource(resourceName);
    }

    private void applyDefaults(ConfigurableEnvironment environment, String propertySourceName, String resourceName) {
        Resource resource = bundledDefaults(resourceName);
        if (!resource.exists()) {
            // only a consumer's shade or repackage filter removes a bundled file; for the
            // no-push defaults that would start pushing telemetry to localhost silently
            throw new IllegalStateException(
                    "Peekaboot defaults resource " + resourceName + " is missing from the classpath");
        }

        try {
            contribute(environment, loadYaml(propertySourceName, resource, resourceName));
            log.debug("Loaded peekaboot defaults from " + resourceName);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load peekaboot defaults from " + resourceName, e);
        }
    }

    private EnumerablePropertySource<?> loadYaml(String propertySourceName, Resource resource, String resourceName)
            throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> propertySources = loader.load(propertySourceName, resource);
        if (propertySources.isEmpty()) {
            throw new IllegalStateException("No property sources loaded from " + resourceName);
        }
        // the yml loader yields map-backed sources, which contribute() has to enumerate
        return (EnumerablePropertySource<?>) propertySources.getFirst();
    }

    /**
     * Boot moves {@code defaultProperties} ({@code SpringApplication.setDefaultProperties})
     * below every other source once the post-processors have run, so a source appended after
     * it would outrank the application's own defaults. Peekaboot's entries go inside that
     * source instead, underneath the application's, which win on overlap.
     */
    private static void contribute(ConfigurableEnvironment environment, EnumerablePropertySource<?> propertySource) {
        MutablePropertySources sources = environment.getPropertySources();
        if (!(sources.get(DefaultPropertiesPropertySource.NAME)
                instanceof EnumerablePropertySource<?> applicationDefaults)) {
            sources.addLast(propertySource);
            return;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        copyInto(merged, propertySource);
        copyInto(merged, applicationDefaults);
        sources.replace(DefaultPropertiesPropertySource.NAME, new DefaultPropertiesPropertySource(merged));
    }

    private static void copyInto(Map<String, Object> target, EnumerablePropertySource<?> source) {
        for (String name : source.getPropertyNames()) {
            target.put(name, source.getProperty(name));
        }
    }

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }
}
