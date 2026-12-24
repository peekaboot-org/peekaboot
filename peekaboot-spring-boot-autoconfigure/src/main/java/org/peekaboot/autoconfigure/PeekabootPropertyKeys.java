package org.peekaboot.autoconfigure;

import java.util.List;
import java.util.Map;

/** Property keys read outside a {@code @ConfigurationProperties} binding. */
final class PeekabootPropertyKeys {

    /** The master switch; has no fallback of its own, see PeekabootDefaultsEnvironmentPostProcessor. */
    static final String ENABLED = "peekaboot.enabled";

    /** The toolbar switch; defaulted from the launch context like {@link #ENABLED}. */
    static final String DEV_TOOLBAR_ENABLED = "peekaboot.dev-toolbar.enabled";

    /** The persistence switch; defaulted from the launch context like {@link #ENABLED}. */
    static final String STORAGE_ENABLED = "peekaboot.storage.enabled";

    /** The trace-persistence switch; on unless set to false, and only while storage is on. */
    static final String STORAGE_TRACES_ENABLED = "peekaboot.storage.traces.enabled";

    /** The lifecycle-feature switch; on unless set to false. */
    static final String LIFECYCLE_ENABLED = "peekaboot.lifecycle.enabled";

    /** The tracing-feature switch; on unless set to false. */
    static final String TRACING_ENABLED = "peekaboot.tracing.enabled";

    /** The async-instrumentation switch; on unless set to false. */
    static final String TRACING_ASYNC_ENABLED = "peekaboot.tracing.async.enabled";

    /** The event-listener-instrumentation switch; on unless set to false. */
    static final String TRACING_EVENT_LISTENERS_ENABLED = "peekaboot.tracing.event-listeners.enabled";

    /** The bind-value capture switch; defaulted from the launch context, on everywhere but a deployment. */
    static final String TRACING_BIND_PARAMETERS_ENABLED = "peekaboot.tracing.bind-parameters.enabled";

    /** The insights-feature switch; on unless set to false. */
    static final String INSIGHTS_ENABLED = "peekaboot.insights.enabled";

    /** The automatic-security switch; detected on for a deployment, off for a local run or a test. */
    static final String SECURITY_ENABLED = "peekaboot.security.enabled";

    /** The error-page switch; defaulted from the launch context like {@link #ENABLED}. */
    static final String ERROR_PAGE_ENABLED = "peekaboot.error-page.enabled";

    /** Makes the error page outrank the application's own, where the page is already enabled. */
    static final String ERROR_PAGE_OVERRIDE = "peekaboot.error-page.override";

    /** The SQL Studio switch; defaulted from the launch context like {@link #ENABLED}. */
    static final String SQL_STUDIO_ENABLED = "peekaboot.sql-studio.enabled";

    /**
     * Every key an auto-configuration is gated on with {@code @ConditionalOnBooleanProperty}.
     * Those conditions match only {@code true}, while the binder also reads {@code yes},
     * {@code on} and {@code 1} as true, so {@link BooleanSwitches} refuses those values.
     */
    static final List<String> BOOLEAN_SWITCHES = List.of(
            ENABLED,
            DEV_TOOLBAR_ENABLED,
            STORAGE_ENABLED,
            STORAGE_TRACES_ENABLED,
            LIFECYCLE_ENABLED,
            TRACING_ENABLED,
            TRACING_ASYNC_ENABLED,
            TRACING_EVENT_LISTENERS_ENABLED,
            TRACING_BIND_PARAMETERS_ENABLED,
            INSIGHTS_ENABLED,
            SECURITY_ENABLED,
            ERROR_PAGE_ENABLED,
            ERROR_PAGE_OVERRIDE,
            SQL_STUDIO_ENABLED);

    /**
     * The switches some condition also gates on with {@code havingValue = false}, which matches
     * only {@code false}, so {@link BooleanSwitches} refuses {@code no}, {@code off} and
     * {@code 0} on these too.
     */
    static final List<String> SWITCHES_ALSO_GATED_ON_FALSE = List.of(ERROR_PAGE_OVERRIDE);

    /**
     * What a switch the detection does not default reads as when nothing sets it: the value its
     * {@code matchIfMissing} condition and its bound property both take. A detected switch falls
     * back to its detected value instead, which is always in the environment.
     */
    static final Map<String, String> UNSET_SWITCH_DEFAULTS = Map.of(
            STORAGE_TRACES_ENABLED, "true",
            LIFECYCLE_ENABLED, "true",
            TRACING_ENABLED, "true",
            TRACING_ASYNC_ENABLED, "true",
            TRACING_EVENT_LISTENERS_ENABLED, "true",
            INSIGHTS_ENABLED, "true",
            ERROR_PAGE_OVERRIDE, "false");

    private PeekabootPropertyKeys() {}
}
