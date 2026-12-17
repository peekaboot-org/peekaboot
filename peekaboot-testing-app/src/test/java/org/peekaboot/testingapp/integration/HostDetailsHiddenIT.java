package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.peekaboot.testingapp.integration.ActuatorInsightsJson.findEnvironmentPropertyValue;
import static org.peekaboot.testingapp.integration.ActuatorInsightsJson.healthComponent;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * {@code peekaboot.insights.host-details.enabled=false} with unmasking allowed: the host facts
 * are left out, and the identity keys are masked until a request asks to unmask them.
 * {@code OverviewHostDetailsHiddenIT} declares the same properties, so the two share a context.
 */
@TestPropertySource(properties = {"peekaboot.insights.host-details.enabled=false", "peekaboot.unmasking.enabled=true"})
class HostDetailsHiddenIT extends TestingAppITBase {

    private static final String INSIGHTS = "/peekaboot/api/actuator/all/insights";

    private static final List<String> IDENTITY_PROPERTIES =
            List.of("user.name", "user.home", "user.dir", "os.version", "os.arch");

    @Test
    void theRuntimeKeepsOnlyWhatNamesNoHost() {
        JsonNode insights = api.getJson(INSIGHTS);
        JsonNode runtime = insights.path("runtime");

        assertThat(runtime.path("hostDetailsHidden").asBoolean(false)).isTrue();
        assertThat(runtime.at("/os/name").asString()).isEqualTo(System.getProperty("os.name"));
        assertThat(List.of(
                        runtime.at("/os/version"),
                        runtime.at("/os/arch"),
                        runtime.path("process"),
                        runtime.at("/machine/cpuModel"),
                        runtime.at("/machine/cpuTopology")))
                .allMatch(JsonNode::isNull);
        assertThat(runtime.at("/machine/networkAddresses")).hasToString("[]");
        assertThat(runtime.path("storage")).hasToString("[]");
        assertThat(runtime.at("/machine/cpuCount").asInt()).isPositive();
        ApiContract.servedBy(api).assertOk(INSIGHTS, insights);
    }

    @Test
    void theDiskSpaceComponentKeepsItsStatusWithoutDetails() {
        JsonNode insightsDiskSpace = healthComponent(api.getJson(INSIGHTS).path("health"), "diskSpace");
        JsonNode healthDiskSpace =
                ApiContract.exchange(api, "/peekaboot/api/health").json().at("/components/diskSpace");

        assertThat(insightsDiskSpace.path("status").asString()).isEqualTo("UP");
        assertThat(insightsDiskSpace.path("details")).hasToString("{}");
        assertThat(healthDiskSpace.path("status").asString()).isEqualTo("UP");
        assertThat(healthDiskSpace.path("details")).hasToString("{}");
    }

    @Test
    void theMetersLeaveTheDiskOut() {
        JsonNode metrics = api.getJson("/peekaboot/api/metrics").path("metrics");

        assertThat(metrics.valueStream().map(meter -> meter.path("name").asString()))
                .contains("jvm.memory.used")
                .noneMatch(name -> name.startsWith("disk."));
    }

    @Test
    void theInsightsLeaveTheDiskOut() {
        JsonNode panels = api.getJson("/peekaboot/api/insights/config").path("panels");

        assertThat(panels.valueStream().map(panel -> panel.path("id").asString()))
                .contains("heap")
                .doesNotContain("disk");
    }

    @Test
    void theHostsIdentityIsMaskedUntilUnmasked() {
        JsonNode masked = api.getJson(INSIGHTS).path("environment");
        JsonNode unmasked = api.getJson(INSIGHTS + "?unmask=true").path("environment");

        for (String key : IDENTITY_PROPERTIES) {
            assertThat(findEnvironmentPropertyValue(masked, key).asString())
                    .as(key)
                    .isEqualTo("******");
            assertThat(findEnvironmentPropertyValue(unmasked, key).asString())
                    .as(key)
                    .isEqualTo(System.getProperty(key));
        }
        assertThat(findEnvironmentPropertyValue(masked, "HOME").asString()).isEqualTo("******");
        assertThat(findEnvironmentPropertyValue(unmasked, "HOME").asString()).isEqualTo(System.getenv("HOME"));
        assertThat(findEnvironmentPropertyValue(masked, "PID").asString()).isEqualTo("******");
        assertThat(findEnvironmentPropertyValue(unmasked, "PID").asString())
                .isEqualTo(String.valueOf(ProcessHandle.current().pid()));
    }
}
