package org.peekaboot.backend.insights.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class PanelConfigLoaderTest {

    private final ClassPathResource defaults = new ClassPathResource("insights/loader-defaults.yml");
    private final ClassPathResource user = new ClassPathResource("insights/loader-user.yml");
    private final ClassPathResource shipped = new ClassPathResource("insights/loader-shipped.yml");
    private final ClassPathResource patch = new ClassPathResource("insights/loader-patch.yml");
    private final ClassPathResource shippedDefaults = new ClassPathResource("peekaboot-insights-defaults.yml");

    private static PanelDef panelNamed(PanelsFile file, String id) {
        return file.panels().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow();
    }

    /**
     * A panel added to the shipped file without {@code enabled: false} renders for every
     * reader; these six are the ones held back for an operator to switch on by id.
     */
    @Test
    void theShippedFileHoldsBackSixPanels() {
        PanelsFile file = PanelConfigLoader.load(shippedDefaults);

        assertThat(file.panels())
                .filteredOn(panel -> Boolean.FALSE.equals(panel.enabled()))
                .extracting(PanelDef::id)
                .containsExactlyInAnyOrder(
                        "thread-states",
                        "hibernate-activity",
                        "executors",
                        "open-files",
                        "tomcat-sessions",
                        "allocation");
    }

    /** The timer's average and maximum, in the unit the frontend renders the panel by. */
    @Test
    void theShippedHttpLatencyPanelChartsAvgAndMaxInMillis() {
        PanelDef latency = panelNamed(PanelConfigLoader.load(shippedDefaults), "http-latency");

        assertThat(latency.unit()).isEqualTo(Unit.MILLIS);
        assertThat(latency.series()).extracting(SeriesDef::stat).containsExactly(Stat.AVG, Stat.MAX);
    }

    /** A series without its own unit is labelled with the panel's, so the per-second rate beside a count needs one. */
    @Test
    void theShippedTomcatSessionsPanelLabelsTheCreationRatePerSecond() {
        PanelDef sessions = panelNamed(PanelConfigLoader.load(shippedDefaults), "tomcat-sessions");

        assertThat(sessions.unit()).isEqualTo(Unit.COUNT);
        assertThat(sessions.series())
                .extracting(SeriesDef::id, SeriesDef::stat, SeriesDef::unit)
                .containsExactly(tuple("active", Stat.VALUE, null), tuple("created", Stat.RATE, Unit.PERSEC));
    }

    @Test
    void loadsDefaultsAlone() {
        PanelsFile file = PanelConfigLoader.load(defaults);
        assertThat(file.panels()).extracting(PanelDef::id).containsExactly("cpu", "heap");
        assertThat(file.tiles()).extracting(TileDef::id).containsExactly("uptime");
        PanelDef heap = file.panels().get(1);
        assertThat(heap.unit()).isEqualTo(Unit.BYTES);
        assertThat(heap.series().get(0).tags()).containsEntry("area", "heap");
    }

    /**
     * The YAML words carry a hyphen the enum constants cannot; the binder's lenient matching
     * is what bridges them, and nothing else in the loader does.
     */
    @Test
    void hyphenatedWordsBindToTheirConstants() {
        PanelsFile file = PanelConfigLoader.load(new ClassPathResource("insights/loader-hyphenated-words.yml"));

        PanelDef net = panelNamed(file, "net");
        assertThat(net.chart()).isEqualTo(Chart.BARS_LINE);
        assertThat(net.unit()).isEqualTo(Unit.BYTES_PERSEC);
        assertThat(net.series()).extracting(SeriesDef::unit).containsExactly(null, Unit.PERSEC);
    }

    /** The Mac's load figure runs past 100 percent, so the process CPU line is derived from CPU time instead. */
    @Test
    void theShippedCpuSeriesReadsCpuTimeAsUtilization() {
        SeriesDef process = panelNamed(PanelConfigLoader.load(shippedDefaults), "cpu").series().stream()
                .filter(series -> series.id().equals("process"))
                .findFirst()
                .orElseThrow();

        assertThat(process.meter()).isEqualTo("process.cpu.time");
        assertThat(process.stat()).isEqualTo(Stat.UTILIZATION);
        assertThat(process.alternatives()).containsExactly(new MeterAlternative("jvm.cpu.time", Map.of()));
    }

    @Test
    void aPanelFileBindsTheUtilizationStat() {
        PanelsFile file = PanelConfigLoader.load(new ClassPathResource("insights/loader-utilization.yml"));

        assertThat(file.panels().get(0).series().get(0).stat()).isEqualTo(Stat.UTILIZATION);
    }

    @Test
    void defaultsStatToValue() {
        PanelsFile file = PanelConfigLoader.load(defaults);
        assertThat(file.panels().get(0).series().get(0).stat()).isEqualTo(Stat.VALUE);
    }

    @Test
    void userPanelReplacesSameIdWhollyAndReorders() {
        PanelsFile file = PanelConfigLoader.merge(PanelConfigLoader.load(defaults), user);
        // heap got order 5 from the user file, so it now sorts first
        assertThat(file.panels()).extracting(PanelDef::id).containsExactly("heap", "cpu", "custom");
        assertThat(file.panels().get(0).title()).isEqualTo("My heap");
    }

    @Test
    void userCanAddDisabledPanels() {
        PanelsFile file = PanelConfigLoader.merge(PanelConfigLoader.load(defaults), user);
        PanelDef custom = file.panels().get(2);
        assertThat(custom.enabled()).isFalse();
        assertThat(custom.series().get(0).stat()).isEqualTo(Stat.RATE);
    }

    /** The website's first by-id example: {@code - id: thread-states / enabled: true}, nothing else. */
    @Test
    void aTitlelessEntrySwitchesAShippedPanelOnByIdAlone() {
        PanelsFile file = PanelConfigLoader.merge(PanelConfigLoader.load(shipped), patch);

        PanelDef threadStates = panelNamed(file, "thread-states");
        assertThat(threadStates.enabled()).isTrue();
        // everything the entry did not mention is the shipped panel's
        assertThat(threadStates.title()).isEqualTo("Thread states");
        assertThat(threadStates.chart()).isEqualTo(Chart.BARS);
        assertThat(threadStates.order()).isEqualTo(60);
        assertThat(threadStates.level()).isEqualTo(1);
        assertThat(threadStates.series()).extracting(SeriesDef::meter).containsExactly("jvm.threads.states");
    }

    /** The website's second by-id example: {@code - id: load / enabled: false}. */
    @Test
    void aTitlelessEntryHidesAShippedPanelWithoutRedefiningIt() {
        PanelsFile file = PanelConfigLoader.merge(PanelConfigLoader.load(shipped), patch);

        PanelDef load = panelNamed(file, "load");
        assertThat(load.enabled()).isFalse();
        assertThat(load.title()).isEqualTo("System load");
        assertThat(load.series()).extracting(SeriesDef::meter).containsExactly("system.load.average.1m");
    }

    /** A title-less entry can only patch a panel that exists; under a new id there is nothing to patch. */
    @Test
    void aTitlelessEntryUnderAnUnknownIdIsRejected() {
        assertThatThrownBy(() -> PanelConfigLoader.merge(
                        PanelConfigLoader.load(shipped), new ClassPathResource("insights/loader-patch-unknown-id.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nothing-ships-under-this-id")
                .hasMessageContaining("title");
    }

    @Test
    void missingUserResourceIsIgnored() {
        PanelsFile file =
                PanelConfigLoader.merge(PanelConfigLoader.load(defaults), new ClassPathResource("insights/nope.yml"));
        assertThat(file.panels()).hasSize(2);
    }

    /** The collector keys its rings by id, so a second definition would silently replace the first. */
    @Test
    void rejectsDuplicatePanelIdsWithinOneFile() {
        assertThatThrownBy(() -> PanelConfigLoader.load(new ClassPathResource("insights/loader-duplicate-panel.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("duplicate panel id 'cpu'");
    }

    @Test
    void rejectsDuplicateSeriesIdsWithinOnePanel() {
        assertThatThrownBy(() -> PanelConfigLoader.load(new ClassPathResource("insights/loader-duplicate-series.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("panel 'heap': duplicate series id 'used'");
    }

    /** A dot in a panel id or a series id lets two panels spell one series id, and the rings hold one series per id. */
    @Test
    void rejectsTwoPanelsWhoseSeriesShareAnIdOnceNamespaced() {
        assertThatThrownBy(() -> PanelConfigLoader.load(new ClassPathResource("insights/loader-colliding-series.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                        "series id 'a.b.c' is produced by panel 'a' (series 'b.c') and panel 'a.b' (series 'c')");
    }

    /** Each file is fine alone; only the merged panels collide. */
    @Test
    void rejectsAnOverrideWhoseSeriesCollidesWithOneOfTheBase() {
        PanelsFile base = PanelConfigLoader.load(new ClassPathResource("insights/loader-colliding-base.yml"));

        assertThatThrownBy(() ->
                        PanelConfigLoader.merge(base, new ClassPathResource("insights/override-colliding-series.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                        "series id 'a.b.c' is produced by panel 'a' (series 'b.c') and panel 'a.b' (series 'c')");
    }

    /** The binder rejects the word; the message still has to say where and what, since it is what the operator reads. */
    @Test
    void rejectsInvalidStatNamingThePropertyAndTheWord() {
        // loader-invalid.yml: single panel whose series has stat: bogus
        assertThatThrownBy(() -> PanelConfigLoader.load(new ClassPathResource("insights/loader-invalid.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("panels[0].series[0].stat")
                .hasMessageContaining("bogus");
    }

    /** subtract-meter changes what value.currentValue subtracts from; rate/avg/max have no such term to subtract from. */
    @Test
    void rejectsSubtractMeterOnAStatOtherThanValue() {
        assertThatThrownBy(
                        () -> PanelConfigLoader.load(new ClassPathResource("insights/loader-subtract-meter-rate.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("panel 'net'")
                .hasMessageContaining("series 'throughput'")
                .hasMessageContaining("stat 'rate'")
                .hasMessageContaining("subtract-meter");
    }

    /** An override written before alternatives existed names one meter and binds unchanged. */
    @Test
    void aSeriesWithoutAlternativesLoadsAsBefore() {
        SeriesDef series = PanelConfigLoader.load(new ClassPathResource("insights/loader-without-alternatives.yml"))
                .panels()
                .get(0)
                .series()
                .get(0);

        assertThat(series.meter()).isEqualTo("a.meter");
        assertThat(series.tags()).containsExactly(entry("k", "v"));
        assertThat(series.alternatives()).isEmpty();
    }

    @Test
    void alternativesLoadInOrderWithTheirTags() {
        SeriesDef series = PanelConfigLoader.load(new ClassPathResource("insights/loader-alternatives.yml"))
                .panels()
                .get(0)
                .series()
                .get(0);

        assertThat(series.alternatives())
                .containsExactly(
                        new MeterAlternative("b.meter", Map.of("k", "w")), new MeterAlternative("c.meter", Map.of()));
    }

    /** OpenTelemetry tag keys carry dots, and the binder must not read them as nested maps. */
    @Test
    void aDottedTagKeyKeepsItsDots() {
        SeriesDef series = PanelConfigLoader.load(new ClassPathResource("insights/loader-dotted-alternative-tag.yml"))
                .panels()
                .get(0)
                .series()
                .get(0);

        assertThat(series.alternatives())
                .singleElement()
                .extracting(MeterAlternative::tags)
                .isEqualTo(Map.of("jvm.memory.type", "heap"));
    }

    @Test
    void anAlternativeWithoutAMeterIsRejected() {
        assertThatThrownBy(() ->
                        PanelConfigLoader.load(new ClassPathResource("insights/loader-alternative-without-meter.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("panel 'heap'")
                .hasMessageContaining("series 'used'")
                .hasMessageContaining("alternative without meter");
    }

    /** The overview maps tile values by id in a flat map, so a second definition would silently replace the first. */
    @Test
    void rejectsDuplicateTileIdsWithinOneFile() {
        assertThatThrownBy(() -> PanelConfigLoader.load(new ClassPathResource("insights/loader-duplicate-tile.yml")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("duplicate tile id 'uptime'");
    }
}
