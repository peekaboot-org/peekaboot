package org.peekaboot.backend.mapper.actuator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.actuator.parsed.HealthResponse;
import org.peekaboot.backend.domain.health.HealthComponent;
import org.peekaboot.backend.domain.health.HealthInfo;
import org.peekaboot.backend.domain.health.HealthStatus;
import org.peekaboot.backend.masking.MaskingEngine;

class HealthMapperTest {

    private final HealthMapper mapper = new HealthMapper(new MaskingEngine(), true);

    @Test
    void mapExtractsStatusAndComponents() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "db",
                        new HealthResponse.ComponentDescriptor(
                                "UP", null, false, Map.of("database", "PostgreSQL"), null)));

        HealthInfo result = mapper.map(health, false);

        assertThat(result.status()).isEqualTo(HealthStatus.UP);
        assertThat(result.components()).hasSize(1);
        assertThat(result.components().get(0).name()).isEqualTo("db");
        assertThat(result.components().get(0).status()).isEqualTo(HealthStatus.UP);
    }

    @Test
    void mapMapsPerComponentStatusIndependentlyOfAggregateStatus() {
        // Aggregate status is UP even though the "cache" component itself is DOWN,
        // proving per-component status is read from the component, not copied
        // from the top-level aggregate.
        HealthResponse health = new HealthResponse(
                "UP", Map.of("cache", new HealthResponse.ComponentDescriptor("DOWN", null, false, Map.of(), null)));

        HealthInfo result = mapper.map(health, false);

        assertThat(result.status()).isEqualTo(HealthStatus.UP);
        assertThat(result.components().get(0).status()).isEqualTo(HealthStatus.DOWN);
    }

    /**
     * A composite contributor - Spring's {@code db} as soon as there are two DataSources,
     * or any custom composite - nests its children under {@code components}. The dashboard
     * shows one flat list, so the children are named after their parent, and the composite
     * itself stays in the list with its aggregate status.
     */
    @Test
    void mapFlattensACompositesChildrenUnderTheParentName() {
        // insertion-ordered like Spring's TreeMap-backed composite, so the flat order is checkable
        Map<String, HealthResponse.ComponentDescriptor> children = new LinkedHashMap<>();
        children.put(
                "primary",
                new HealthResponse.ComponentDescriptor("UP", null, false, Map.of("database", "PostgreSQL"), null));
        children.put(
                "reporting",
                new HealthResponse.ComponentDescriptor("DOWN", null, false, Map.of("error", "refused"), null));
        HealthResponse health = new HealthResponse(
                "DOWN", Map.of("db", new HealthResponse.ComponentDescriptor("DOWN", null, false, null, children)));

        HealthInfo result = mapper.map(health, false);

        assertThat(result.components())
                .extracting(HealthComponent::name, HealthComponent::status)
                .containsExactly(
                        tuple("db", HealthStatus.DOWN),
                        tuple("db/primary", HealthStatus.UP),
                        tuple("db/reporting", HealthStatus.DOWN));
        assertThat(result.components().get(0).details()).isEmpty();
        assertThat(result.components().get(1).details()).containsEntry("database", "PostgreSQL");
    }

    /** The disk check's path and sizes describe the host; its status is the application's health. */
    @Test
    void hidingHostDetailsEmptiesTheDiskSpaceDetails() {
        Map<String, HealthResponse.ComponentDescriptor> components = new LinkedHashMap<>();
        components.put(
                "diskSpace",
                new HealthResponse.ComponentDescriptor(
                        "UP", null, false, Map.of("total", 1000L, "free", 500L, "path", "/srv/app"), null));
        components.put(
                "db",
                new HealthResponse.ComponentDescriptor("UP", null, false, Map.of("database", "PostgreSQL"), null));

        HealthInfo result =
                new HealthMapper(new MaskingEngine(), false).map(new HealthResponse("UP", components), true);

        assertThat(result.components())
                .extracting(HealthComponent::name, HealthComponent::status, HealthComponent::details)
                .containsExactly(
                        tuple("diskSpace", HealthStatus.UP, Map.of()),
                        tuple("db", HealthStatus.UP, Map.of("database", "PostgreSQL")));
    }

    @Test
    void mapHandlesNullInput() {
        HealthInfo result = mapper.map(null, false);
        assertThat(result.status()).isEqualTo(HealthStatus.UNKNOWN);
        assertThat(result.components()).isEmpty();
    }

    @Test
    void mapExtractsComponentDetails() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "db",
                        new HealthResponse.ComponentDescriptor(
                                "UP",
                                null,
                                false,
                                Map.of("database", "PostgreSQL", "validationQuery", "isValid()"),
                                null)));

        HealthInfo result = mapper.map(health, false);

        assertThat(result.components()).hasSize(1);
        assertThat(result.components().get(0).details()).containsEntry("database", "PostgreSQL");
    }

    /**
     * A consuming app's custom HealthIndicator can put anything in its details map -
     * unlike the built-in indicators, its shape isn't controlled by Peekaboot at all.
     */
    @Test
    void mapMasksASensitiveKeyInComponentDetails() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "customIndicator",
                        new HealthResponse.ComponentDescriptor(
                                "UP",
                                null,
                                false,
                                Map.of("apiKey", "sk-abcdefghijklmnopqrstuvwxyz012345678", "region", "eu-west-1"),
                                null)));

        HealthInfo result = mapper.map(health, false);

        Map<String, Object> details = result.components().get(0).details();
        assertThat(details).containsEntry("apiKey", "******");
        assertThat(details).containsEntry("region", "eu-west-1");
    }

    @Test
    void mapReturnsRealValueWhenUnmaskIsTrue() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "customIndicator",
                        new HealthResponse.ComponentDescriptor(
                                "UP", null, false, Map.of("apiKey", "sk-abcdefghijklmnopqrstuvwxyz012345678"), null)));

        HealthInfo result = mapper.map(health, true);

        assertThat(result.components().get(0).details())
                .containsEntry("apiKey", "sk-abcdefghijklmnopqrstuvwxyz012345678");
    }

    @Test
    void mapLeavesNonStringDetailValuesUntouched() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "diskSpace",
                        new HealthResponse.ComponentDescriptor(
                                "UP", null, false, Map.of("total", 500_000_000L, "free", 250_000_000L), null)));

        HealthInfo result = mapper.map(health, false);

        Map<String, Object> details = result.components().get(0).details();
        assertThat(details).containsEntry("total", 500_000_000L);
        assertThat(details).containsEntry("free", 250_000_000L);
    }
}
