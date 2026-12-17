package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** {@code HostDetailsHiddenIT} declares the same properties, so the two share a context. */
@TestPropertySource(properties = {"peekaboot.insights.host-details.enabled=false", "peekaboot.unmasking.enabled=true"})
class OverviewHostDetailsHiddenIT extends PlaywrightTestBase {

    private static final String HIDDEN_LINE = "Host details are hidden (peekaboot.insights.host-details.enabled=false)";

    @Test
    void theRuntimeCardSaysHostDetailsAreHidden() {
        openDashboard();
        page.waitForSelector("#os-info .pk-empty");
        page.waitForSelector("#machine-info .pk-kv");
        page.waitForSelector("#memory-info .pk-kv");

        assertThat(page.textContent("#os-info .pk-empty")).isEqualTo(HIDDEN_LINE);
        assertThat(page.locator("#os-info .pk-kv__key").allTextContents()).containsExactly("OS");
        assertThat(dashboard.kvValue("#os-info", "OS")).isEqualTo(System.getProperty("os.name"));
        assertThat(page.locator("#machine-info .pk-kv__key").allTextContents())
                .contains("CPU Cores")
                .doesNotContain("CPU Model");
        assertThat(page.locator("#machine-net-tabs").count()).isZero();
        assertThat(page.locator("#memory-info .pk-section").count())
                .as("the heap meter and no disk")
                .isEqualTo(1);
        assertThat(dashboard.kvValue("#memory-info", "Heap")).isNotBlank();
    }

    /** The line is what the card has to say even where the info endpoint named no OS. */
    @Test
    void theHiddenLineShowsWithoutAnOsSection() {
        serveRuntimeRewrittenBy(runtime -> runtime.putNull("os"));
        openDashboard();
        page.waitForSelector("#os-info .pk-empty");

        assertThat(page.textContent("#os-info")).isEqualTo(HIDDEN_LINE);
    }
}
