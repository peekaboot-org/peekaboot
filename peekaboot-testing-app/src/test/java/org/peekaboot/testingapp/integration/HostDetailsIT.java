package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.integration.ActuatorInsightsJson.findEnvironmentPropertyValue;
import static org.peekaboot.testingapp.integration.ActuatorInsightsJson.healthComponent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** With {@code peekaboot.insights.host-details.enabled} unset, every host fact is served. {@code HostDetailsHiddenIT} turns it off. */
class HostDetailsIT extends TestingAppITBase {

    private static final String INSIGHTS = "/peekaboot/api/actuator/all/insights";

    @Test
    void theRuntimeCarriesTheProcessAndTheDisk() {
        JsonNode runtime = api.getJson(INSIGHTS).path("runtime");

        assertThat(runtime.path("hostDetailsHidden").asBoolean(true)).isFalse();
        assertThat(runtime.path("process").path("pid").asLong())
                .isEqualTo(ProcessHandle.current().pid());
        assertThat(runtime.path("storage").size()).isPositive();
    }

    @Test
    void theDiskSpaceComponentCarriesItsSizes() {
        JsonNode insightsDiskSpace = healthComponent(api.getJson(INSIGHTS).path("health"), "diskSpace");
        JsonNode healthDiskSpace =
                ApiContract.exchange(api, "/peekaboot/api/health").json().at("/components/diskSpace");

        assertThat(insightsDiskSpace.path("details").has("total")).isTrue();
        assertThat(healthDiskSpace.path("details").has("total")).isTrue();
    }

    @Test
    void theMetersShowTheDisk() {
        JsonNode metrics = api.getJson("/peekaboot/api/metrics").path("metrics");

        assertThat(metrics.valueStream().map(meter -> meter.path("name").asString()))
                .contains("disk.free", "disk.total");
    }

    @Test
    void theInsightsShowTheDisk() {
        JsonNode panels = api.getJson("/peekaboot/api/insights/config").path("panels");

        assertThat(panels.valueStream().map(panel -> panel.path("id").asString()))
                .contains("disk");
    }

    @Test
    void theEnvironmentShowsTheProcessUser() {
        JsonNode environment = api.getJson(INSIGHTS).path("environment");

        assertThat(findEnvironmentPropertyValue(environment, "user.name").asString())
                .isEqualTo(System.getProperty("user.name"));
    }
}
