package org.peekaboot.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.peekaboot.backend.tracing.config.PeekabootTracingProperties;
import org.springframework.boot.convert.DurationStyle;
import tools.jackson.databind.JsonNode;

/**
 * The configuration processor's output in this module's own classes, which an IDE reads to
 * document peekaboot.* keys. A compile that hands the processor class files instead of sources
 * writes every property without its description or default, and the jar ships that.
 */
class ConfigurationMetadataTest {

    @Test
    void everyPropertyCarriesADescription() throws IOException, URISyntaxException {
        JsonNode properties = metadata().path("properties");

        assertThat(properties.size()).as("the properties the processor found").isPositive();
        assertThat(properties
                        .valueStream()
                        .filter(property ->
                                property.path("description").asString("").isBlank())
                        .map(property -> property.path("name").asString()))
                .as("properties without a description")
                .isEmpty();
    }

    /** The processor reads a default off the field initializer, which only a source file holds. */
    @Test
    void aPropertyCarriesTheDefaultItsFieldIsInitialisedWith() throws IOException, URISyntaxException {
        JsonNode slowSpan = property("peekaboot.tracing.slow-span-threshold");

        assertThat(DurationStyle.detectAndParse(slowSpan.path("defaultValue").asString(), ChronoUnit.MILLIS))
                .isEqualTo(new PeekabootTracingProperties().getSlowSpanThreshold());
    }

    /** A switch no launch decides shows its field's initializer as the default. */
    @Test
    void theHostDetailsSwitchDefaultsToOn() throws IOException, URISyntaxException {
        assertThat(property("peekaboot.insights.host-details.enabled").path("defaultValue"))
                .hasToString("true");
    }

    /** The value comes from the launch, so the IDE shows none; the description says which. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "peekaboot.enabled",
                "peekaboot.dev-toolbar.enabled",
                "peekaboot.storage.enabled",
                "peekaboot.error-page.enabled",
                "peekaboot.security.enabled",
                "peekaboot.sql-studio.enabled",
                "peekaboot.tracing.bind-parameters.enabled"
            })
    void aDetectedSwitchCarriesNoDefault(String name) throws IOException, URISyntaxException {
        JsonNode property = property(name);

        assertThat(property.has("defaultValue")).isFalse();
        assertThat(property.path("description").asString())
                .contains("local run")
                .contains("deployment");
    }

    @Test
    void aThresholdIsADuration() throws IOException, URISyntaxException {
        JsonNode properties = metadata().path("properties");

        assertThat(List.of(
                        "slow-trace-threshold",
                        "slow-span-threshold",
                        "very-slow-span-threshold",
                        "slow-query-threshold",
                        "held-connection-threshold"))
                .allSatisfy(key -> assertThat(properties
                                .valueStream()
                                .filter(property -> ("peekaboot.tracing." + key)
                                        .equals(property.path("name").asString()))
                                .map(property -> property.path("type").asString()))
                        .containsExactly("java.time.Duration"));
        assertThat(properties
                        .valueStream()
                        .map(property -> property.path("name").asString())
                        .filter(name -> name.endsWith("-threshold-ms")))
                .isEmpty();
    }

    private static JsonNode property(String name) throws IOException, URISyntaxException {
        return metadata()
                .path("properties")
                .valueStream()
                .filter(property -> name.equals(property.path("name").asString()))
                .findFirst()
                .orElseThrow();
    }

    /** Read off this module's classes directory, never off the classpath, where Spring Boot's own jars carry the same name. */
    private static JsonNode metadata() throws IOException, URISyntaxException {
        Path classes = Path.of(PeekabootProperties.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        return PeekabootJson.MAPPER.readTree(
                Files.readString(classes.resolve("META-INF/spring-configuration-metadata.json")));
    }
}
