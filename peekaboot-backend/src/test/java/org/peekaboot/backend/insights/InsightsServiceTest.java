package org.peekaboot.backend.insights;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.config.PeekabootProperties;
import org.peekaboot.backend.insights.config.Chart;
import org.peekaboot.backend.insights.config.InsightsProperties;
import org.peekaboot.backend.insights.config.Unit;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

class InsightsServiceTest {

    private SimpleMeterRegistry registry;
    private FakeCpuTime cpuTime;
    private InsightsService service;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        cpuTime = new FakeCpuTime(registry, "process.cpu.time"); // resolves the cpu panel's first series
        service = new InsightsService(
                registry,
                new InsightsProperties(),
                new DefaultResourceLoader(),
                InsightsCollectors.noOpListener(),
                null,
                new PeekabootProperties.Storage.Insights());
    }

    @Test
    void configListsEnabledPanelsInOrderWithNamespacedSeriesIds() {
        InsightsConfigResponse config = service.config();
        assertThat(config.levels()).hasSize(3);
        assertThat(config.levels().get(0).intervalMs()).isEqualTo(10_000);
        assertThat(config.panels().get(0).id()).isEqualTo("cpu");
        assertThat(config.panels().get(0).series().get(0).id()).isEqualTo("cpu.process");
        assertThat(config.panels())
                .extracting(InsightsConfigResponse.Panel::id)
                .doesNotContain("thread-states"); // disabled by default
        assertThat(config.tiles()).hasSize(4);
    }

    /** The frontend renders a series by unit; the shipped latency panel must keep saying millis. */
    @Test
    void theHttpLatencyPanelChartsItsSeriesInMillis() {
        InsightsConfigResponse.Panel latency = service.config().panels().stream()
                .filter(panel -> "http-latency".equals(panel.id()))
                .findFirst()
                .orElseThrow();

        assertThat(latency.unit()).isEqualTo(Unit.MILLIS);
        assertThat(latency.series())
                .extracting(InsightsConfigResponse.Series::id)
                .containsExactly("http-latency.avg", "http-latency.max");
    }

    /** The one shipped panel drawn as bars behind a line; its YAML word only binds through lenient matching. */
    @Test
    void theGcPanelIsChartedAsBarsBehindALine() {
        assertThat(service.config().panels())
                .filteredOn(panel -> "gc".equals(panel.id()))
                .singleElement()
                .extracting(InsightsConfigResponse.Panel::chart)
                .isEqualTo(Chart.BARS_LINE);
    }

    /** No shipped tile resolves on a bare registry; each has to leave as null, never as NaN. */
    @Test
    void configMapsAnUnresolvedTileValueToNull() {
        List<InsightsConfigResponse.Tile> tiles = service.config().tiles();

        assertThat(tiles).isNotEmpty();
        assertThat(tiles).extracting(InsightsConfigResponse.Tile::value).containsOnlyNulls();
    }

    /** The cpu panel is charted in percent and names no unit per series; the panel unit applies to every series that names none. */
    @Test
    void theCpuPanelServesItsSeriesAsPercentages() {
        service.collector().tick(10_000);
        cpuTime.use(1.0, 10_000);
        service.collector().tick(20_000);

        assertThat(InsightsCollectors.ticks(service.collector()).values().get("cpu.process"))
                .hasSize(2)
                .endsWith(100.0);
    }

    /**
     * The bundled panels reach the service through the injected {@link ResourceLoader},
     * not through a classloader of its own choosing: a host application that supplies its
     * own loader has to be able to see, and to answer, the request.
     */
    @Test
    void theBundledPanelConfigIsAskedForThroughTheResourceLoader() {
        List<String> requested = new ArrayList<>();
        ResourceLoader recording = new DefaultResourceLoader() {
            @Override
            public Resource getResource(String location) {
                requested.add(location);
                return super.getResource(location);
            }
        };

        InsightsService loaded = new InsightsService(
                registry,
                new InsightsProperties(),
                recording,
                InsightsCollectors.noOpListener(),
                null,
                new PeekabootProperties.Storage.Insights());

        assertThat(requested).contains("classpath:peekaboot-insights-defaults.yml");
        assertThat(loaded.config().panels())
                .extracting(InsightsConfigResponse.Panel::id)
                .contains("cpu", "heap");
    }

    @Test
    void logsMemoryEstimateOnStart() {
        try (LogCapture logs = LogCapture.attach(InsightsService.class)) {
            service.start();
            service.stop();
            assertThat(logs.appender().list).anySatisfy(event -> {
                assertThat(event.getFormattedMessage()).contains("Peekaboot insights:");
                assertThat(event.getFormattedMessage()).contains("series");
                assertThat(event.getFormattedMessage()).containsPattern("~\\d+(\\.\\d+)? MB");
            });
        }
    }

    /**
     * A meter the operator named and that never shows up is most likely a typo, worth a
     * warning. A shipped series is only as good as the application's meters: no DataSource
     * means no hikaricp meters, and that is no fault of anyone's. A panel patched by id
     * alone still draws the shipped series.
     */
    @Test
    void anUnresolvedSeriesWarnsOnlyWhenTheOperatorDefinedIt() {
        InsightsService custom = withUserPanels("classpath:insights/user-series-provenance.yml");

        try (LogCapture logs = LogCapture.attach(SeriesSampler.class, Level.DEBUG)) {
            for (int tick = 0; tick < 3; tick++) {
                custom.collector().tick(10_000);
            }

            assertThat(logs.appender().list)
                    .filteredOn(event -> event.getLevel() == Level.WARN)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Peekaboot insights: series 'custom.typo': meter 'my.typo.meter' did not resolve"
                            + " to any meter across 3 ticks");
            assertThat(logs.appender().list)
                    .filteredOn(event -> event.getLevel() == Level.DEBUG)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .anySatisfy(message -> assertThat(message).contains("series 'load.load1m'"))
                    .anySatisfy(message -> assertThat(message).contains("series 'db-pool.total'"));
        }
    }

    /** OpenTelemetry conventions rename the thread-state meter and spell its states with an underscore. */
    @Test
    void theThreadStatesPanelReadsOpenTelemetryThreadCounts() {
        Gauge.builder("jvm.thread.count", () -> 4)
                .tag("jvm.thread.state", "timed_waiting")
                .register(registry);
        InsightsService threadStates = withUserPanels("classpath:insights/thread-states-on.yml");

        threadStates.collector().tick(10_000);

        assertThat(InsightsCollectors.ticks(threadStates.collector()).values().get("thread-states.timed-waiting"))
                .containsExactly(4.0);
    }

    /** The service over the bundled panels plus the operator's override at {@code location}. */
    private InsightsService withUserPanels(String location) {
        InsightsProperties properties = new InsightsProperties();
        properties.setConfigLocation(location);
        return new InsightsService(
                registry,
                properties,
                new DefaultResourceLoader(),
                InsightsCollectors.noOpListener(),
                null,
                new PeekabootProperties.Storage.Insights());
    }
}
