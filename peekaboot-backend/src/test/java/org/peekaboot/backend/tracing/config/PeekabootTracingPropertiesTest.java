package org.peekaboot.backend.tracing.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.diagnostics.FailureAnalyzedException;
import org.springframework.core.convert.ConverterNotFoundException;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class PeekabootTracingPropertiesTest {

    private static PeekabootTracingProperties bind(String property, String value) {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("peekaboot.tracing." + property, value)));
        return binder.bind("peekaboot.tracing", Bindable.of(PeekabootTracingProperties.class))
                .get();
    }

    /** At 1 every span that ran a query would report it as repeated. */
    @ParameterizedTest
    @ValueSource(ints = {1, 0, -3})
    void refusesARepeatedQueryThresholdBelowTwoWhileBinding(int threshold) {
        assertThatThrownBy(() -> bind("repeated-query-threshold", String.valueOf(threshold)))
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                        "peekaboot.tracing.repeated-query-threshold must be at least 2 (" + threshold + " configured)");
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 5})
    void bindsARepeatedQueryThresholdFromTwo(int threshold) {
        assertThat(bind("repeated-query-threshold", String.valueOf(threshold)).getRepeatedQueryThreshold())
                .isEqualTo(threshold);
    }

    /** A negative ring size names nothing, so it fails at binding instead of keeping no line by accident. */
    @ParameterizedTest
    @ValueSource(ints = {-1, -1000})
    void refusesANegativeUntracedLogCapWhileBinding(int cap) {
        assertThatThrownBy(() -> bind("max-untraced-logs", String.valueOf(cap)))
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("peekaboot.tracing.max-untraced-logs must be at least 0 (" + cap + " configured)");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 5000})
    void bindsAnUntracedLogCapFromZero(int cap) {
        assertThat(bind("max-untraced-logs", String.valueOf(cap)).getMaxUntracedLogs())
                .isEqualTo(cap);
    }

    /** Below 1 the All bucket and a trace's spans evict every input as it arrives; below 0 the other caps name nothing. */
    @ParameterizedTest
    @CsvSource({
        "max-traces,0,1",
        "max-traces,-1,1",
        "max-spans-per-trace,0,1",
        "max-error-traces,-1,0",
        "max-slow-traces,-1,0",
        "max-logs-per-trace,-1,0"
    })
    void refusesACapBelowItsFloorWhileBinding(String property, int value, int floor) {
        assertThatThrownBy(() -> bind(property, String.valueOf(value)))
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                        "peekaboot.tracing." + property + " must be at least " + floor + " (" + value + " configured)");
    }

    @ParameterizedTest
    @CsvSource({
        "max-traces,1",
        "max-spans-per-trace,1",
        "max-error-traces,0",
        "max-slow-traces,0",
        "max-logs-per-trace,0"
    })
    void bindsACapAtItsFloor(String property, int value) {
        assertThatCode(() -> bind(property, String.valueOf(value))).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({
        "slow-trace-threshold",
        "slow-span-threshold",
        "very-slow-span-threshold",
        "slow-query-threshold",
        "held-connection-threshold"
    })
    void bindsABareThresholdAsMilliseconds(String key) {
        assertThat(thresholdOf(bind(key, "250"), key)).isEqualTo(Duration.ofMillis(250));
        assertThat(thresholdOf(bind(key, "2s"), key)).isEqualTo(Duration.ofSeconds(2));
    }

    /** Every comparison runs in whole milliseconds, so anything finer would read as 0 and mark everything slow. */
    @ParameterizedTest
    @CsvSource({
        "slow-trace-threshold,0,PT0S",
        "slow-span-threshold,-5,PT-0.005S",
        "very-slow-span-threshold,500us,PT0.0005S",
        "slow-query-threshold,0ms,PT0S",
        "held-connection-threshold,0ms,PT0S"
    })
    void refusesAThresholdBelowOneMillisecond(String key, String value, String shown) {
        assertThatThrownBy(() -> bind(key, value))
                .isInstanceOf(BindException.class)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("peekaboot.tracing." + key + " must be at least 1ms (" + shown + " configured)");
    }

    @Test
    void theThresholdDefaultsAreUnchanged() {
        PeekabootTracingProperties properties = new PeekabootTracingProperties();

        assertThat(properties.getSlowTraceThreshold()).isEqualTo(Duration.ofSeconds(1));
        assertThat(properties.getSlowSpanThreshold()).isEqualTo(Duration.ofMillis(100));
        assertThat(properties.getVerySlowSpanThreshold()).isEqualTo(Duration.ofMillis(500));
        assertThat(properties.getSlowQueryThreshold()).isEqualTo(Duration.ofMillis(50));
        assertThat(properties.getHeldConnectionThreshold()).isEqualTo(Duration.ofMillis(100));
        assertThatCode(properties::validate).doesNotThrowAnyException();
    }

    @Test
    void refusesAVerySlowSpanThresholdBelowTheSlowOne() {
        PeekabootTracingProperties properties = new PeekabootTracingProperties();
        properties.setSlowSpanThreshold(Duration.ofMillis(300));
        properties.setVerySlowSpanThreshold(Duration.ofMillis(200));

        assertThatThrownBy(properties::validate).isInstanceOfSatisfying(FailureAnalyzedException.class, failure -> {
            assertThat(failure.analysis().getDescription())
                    .contains("peekaboot.tracing.very-slow-span-threshold (200ms) is below"
                            + " peekaboot.tracing.slow-span-threshold (300ms)");
            assertThat(failure.analysis().getAction()).contains("at least peekaboot.tracing.slow-span-threshold");
        });
    }

    @Test
    void acceptsEqualSpanThresholds() {
        PeekabootTracingProperties properties = new PeekabootTracingProperties();
        properties.setSlowSpanThreshold(Duration.ofMillis(300));
        properties.setVerySlowSpanThreshold(Duration.ofMillis(300));

        assertThatCode(properties::validate).doesNotThrowAnyException();
    }

    @Test
    void bindsTheTracingSwitchesUnderEnabled() {
        PeekabootTracingProperties unset = new PeekabootTracingProperties();
        assertThat(unset.getAsync().isEnabled()).isTrue();
        assertThat(unset.getEventListeners().isEnabled()).isTrue();

        assertThat(bind("async.enabled", "false").getAsync().isEnabled()).isFalse();
        assertThat(bind("event-listeners.enabled", "false").getEventListeners().isEnabled())
                .isFalse();
    }

    /** The upgrade notes rely on this: a leftover scalar at an old switch key stops startup and names the key. */
    @ParameterizedTest
    @ValueSource(strings = {"async", "event-listeners"})
    void aScalarAtAnOldSwitchKeyFailsTheBinding(String key) {
        assertThatThrownBy(() -> bind(key, "false"))
                .isInstanceOf(BindException.class)
                .hasMessageContaining("peekaboot.tracing." + key)
                .rootCause()
                .isInstanceOf(ConverterNotFoundException.class);
    }

    /** Boot maps environment variables only for the source named systemEnvironment, so the old keys are pinned there too. */
    @ParameterizedTest
    @CsvSource({
        "PEEKABOOT_TRACING_ASYNC,peekaboot.tracing.async",
        "PEEKABOOT_TRACING_EVENTLISTENERS,peekaboot.tracing.event-listeners"
    })
    void aScalarAtAnOldSwitchEnvironmentVariableFailsTheBinding(String variable, String key) {
        var environment = new SystemEnvironmentPropertySource("systemEnvironment", Map.of(variable, "false"));
        Binder binder = new Binder(ConfigurationPropertySources.from(environment));

        assertThatThrownBy(() -> binder.bind("peekaboot.tracing", Bindable.of(PeekabootTracingProperties.class)))
                .isInstanceOf(BindException.class)
                .hasMessageContaining(key)
                .rootCause()
                .isInstanceOf(ConverterNotFoundException.class);
    }

    private static Object thresholdOf(PeekabootTracingProperties properties, String key) {
        String property = Pattern.compile("-(\\p{Lower})")
                .matcher(key)
                .replaceAll(match -> match.group(1).toUpperCase(Locale.ROOT));
        return new BeanWrapperImpl(properties).getPropertyValue(property);
    }
}
