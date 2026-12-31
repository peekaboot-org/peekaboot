package org.peekaboot.backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.util.unit.DataSize;

class PeekabootPropertiesTest {

    private static PeekabootProperties bind(String property, String value) {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("peekaboot." + property, value)));
        return binder.bind("peekaboot", Bindable.of(PeekabootProperties.class)).get();
    }

    /** A sibling value makes the Binder visit the storage block, so the empty key is bound rather than skipped with it. */
    private static PeekabootProperties bindBesideAStorageValue(String property, String value) {
        Binder binder = new Binder(new MapConfigurationPropertySource(
                Map.of("peekaboot." + property, value, "peekaboot.storage.dir", "/tmp/peekaboot")));
        return binder.bind("peekaboot", Bindable.of(PeekabootProperties.class)).get();
    }

    @Test
    void masksTheClientAddressHeadersByDefault() {
        assertThat(new PeekabootProperties().getMasking().getRequestHeaders())
                .containsExactly(
                        "X-Forwarded-For",
                        "X-Real-IP",
                        "Forwarded",
                        "CF-Connecting-IP",
                        "CF-Connecting-IPv6",
                        "Cf-Pseudo-IPv4",
                        "True-Client-IP",
                        "X-Client-IP",
                        "X-Cluster-Client-IP",
                        "Fastly-Client-IP",
                        "Fly-Client-IP",
                        "X-Original-Forwarded-For",
                        "X-Envoy-External-Address");
    }

    @Test
    void aConfiguredListReplacesTheDefault() {
        assertThat(bind("masking.request-headers", "X-Visitor").getMasking().getRequestHeaders())
                .containsExactly("X-Visitor");
    }

    @Test
    void anEmptyListMasksNone() {
        assertThat(bind("masking.request-headers", "").getMasking().getRequestHeaders())
                .isEmpty();
    }

    @Test
    void trimsTheConfiguredHeaderNames() {
        assertThat(bind("masking.request-headers", "X-One, x-two").getMasking().getRequestHeaders())
                .containsExactly("X-One", "x-two");
    }

    /** Folding decides only what a trace shows first; one control reveals the rest. */
    @Test
    void foldsStackTracesByDefault() {
        assertThat(new PeekabootProperties().getStackTrace().isFold()).isTrue();
    }

    @Test
    void theTraceJournalFlushesEverySecondAndFoldsAt64Megabytes() {
        PeekabootProperties.Storage.Traces traces =
                new PeekabootProperties().getStorage().getTraces();

        assertThat(traces.isEnabled()).isTrue();
        assertThat(traces.getFlushInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(traces.getMaxJournalSize()).isEqualTo(DataSize.ofMegabytes(64));
    }

    @Test
    void bindsTheTraceJournalSettings() {
        assertThat(bind("storage.traces.flush-interval", "250ms")
                        .getStorage()
                        .getTraces()
                        .getFlushInterval())
                .isEqualTo(Duration.ofMillis(250));
        assertThat(bind("storage.traces.max-journal-size", "8MB")
                        .getStorage()
                        .getTraces()
                        .getMaxJournalSize())
                .isEqualTo(DataSize.ofMegabytes(8));
    }

    /** A flush interval or a journal size of nothing names nothing, so it fails at binding. */
    @Test
    void refusesANonPositiveFlushIntervalOrJournalSize() {
        assertThatThrownBy(() -> bind("storage.traces.flush-interval", "0s"))
                .isInstanceOf(BindException.class)
                .rootCause()
                .hasMessage("peekaboot.storage.traces.flush-interval must be positive (PT0S configured)");
        assertThatThrownBy(() -> bind("storage.traces.flush-interval", "-1s"))
                .isInstanceOf(BindException.class)
                .rootCause()
                .hasMessage("peekaboot.storage.traces.flush-interval must be positive (PT-1S configured)");
        assertThatThrownBy(() -> bind("storage.traces.max-journal-size", "0B"))
                .isInstanceOf(BindException.class)
                .rootCause()
                .hasMessage("peekaboot.storage.traces.max-journal-size must be positive (0B configured)");
    }

    @Test
    void theInsightsHistoryIsWrittenEveryMinuteByDefault() {
        PeekabootProperties.Storage.Insights insights =
                new PeekabootProperties().getStorage().getInsights();

        assertThat(insights.getInterval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(insights.getMaxAge()).isNull();
    }

    @Test
    void bindsTheInsightsHistorySettings() {
        assertThat(bind("storage.insights.interval", "30s")
                        .getStorage()
                        .getInsights()
                        .getInterval())
                .isEqualTo(Duration.ofSeconds(30));
        assertThat(bind("storage.insights.max-age", "7d")
                        .getStorage()
                        .getInsights()
                        .getMaxAge())
                .isEqualTo(Duration.ofDays(7));
    }

    /** The snapshot writer schedules in whole milliseconds; a finer or empty interval would kill it on its first boundary. */
    @ParameterizedTest
    @CsvSource({"0s,PT0S", "-1s,PT-1S", "500us,PT0.0005S", "1500us,PT0.0015S"})
    void refusesAnInsightsIntervalThatIsNotAWholePositiveMillisecond(String configured, String shown) {
        assertThatThrownBy(() -> bind("storage.insights.interval", configured))
                .isInstanceOf(BindException.class)
                .rootCause()
                .hasMessage("peekaboot.storage.insights.interval must be a positive whole number of milliseconds ("
                        + shown + " configured)");
    }

    @ParameterizedTest
    @CsvSource({"0s,PT0S", "-1s,PT-1S"})
    void refusesANonPositiveInsightsMaxAge(String configured, String shown) {
        assertThatThrownBy(() -> bind("storage.insights.max-age", configured))
                .isInstanceOf(BindException.class)
                .rootCause()
                .hasMessage("peekaboot.storage.insights.max-age must be positive (" + shown + " configured)");
    }

    /** Boot's Binder leaves the block and its default alone for a key with no value, so only a caller can pass null. */
    @Test
    void keepsTheInsightsDefaultsForAKeyWithNoValue() {
        var block = bindBesideAStorageValue("storage.insights", "").getStorage().getInsights();
        var interval = bindBesideAStorageValue("storage.insights.interval", "")
                .getStorage()
                .getInsights();

        assertThat(block).isNotNull();
        assertThat(block.getInterval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(interval.getInterval()).isEqualTo(Duration.ofMinutes(1));
    }

    @Test
    void refusesAnInsightsIntervalOrBlockSetToNullByACaller() {
        assertThatThrownBy(() -> new PeekabootProperties.Storage.Insights().setInterval(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("peekaboot.storage.insights.interval must be a positive whole number of milliseconds"
                        + " (null configured)");
        assertThatThrownBy(() -> new PeekabootProperties.Storage().setInsights(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("peekaboot.storage.insights must not be null");
    }

    @Test
    void theHealthReportWaitsTenSecondsByDefault() {
        assertThat(new PeekabootProperties().getHealth().getTimeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void bindsTheHealthTimeout() {
        assertThat(bind("health.timeout", "200ms").getHealth().getTimeout()).isEqualTo(Duration.ofMillis(200));
    }

    /** A deadline of nothing would report every check DOWN, so it fails at binding. */
    @Test
    void refusesANonPositiveHealthTimeout() {
        assertThatThrownBy(() -> bind("health.timeout", "0s"))
                .isInstanceOf(BindException.class)
                .rootCause()
                .hasMessage("peekaboot.health.timeout must be positive (PT0S configured)");
        assertThatThrownBy(() -> bind("health.timeout", "-1s"))
                .isInstanceOf(BindException.class)
                .rootCause()
                .hasMessage("peekaboot.health.timeout must be positive (PT-1S configured)");
    }

    @Test
    void aStatementOfSqlStudioMayRunThirtySecondsByDefault() {
        assertThat(new PeekabootProperties().getSqlStudio().getTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(new PeekabootProperties().getSqlStudio().isEnabled()).isFalse();
    }

    @Test
    void bindsSqlStudio() {
        assertThat(bind("sql-studio.timeout", "5s").getSqlStudio().getTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(bind("sql-studio.enabled", "true").getSqlStudio().isEnabled())
                .isTrue();
    }

    /** A driver takes zero for no timeout at all. */
    @ParameterizedTest
    @ValueSource(strings = {"0s", "-1s"})
    void refusesANonPositiveSqlStudioTimeout(String timeout) {
        assertThatThrownBy(() -> bind("sql-studio.timeout", timeout))
                .isInstanceOf(BindException.class)
                .rootCause()
                .hasMessage("peekaboot.sql-studio.timeout must be positive (" + DurationStyle.detectAndParse(timeout)
                        + " configured)");
    }

    @Test
    void looksUpTheNamesOfAddressesByDefault() {
        assertThat(new PeekabootProperties().getReverseDns().isEnabled()).isTrue();
    }

    @Test
    void bindsTheReverseDnsSwitch() {
        assertThat(bind("reverse-dns.enabled", "false").getReverseDns().isEnabled())
                .isFalse();
    }
}
