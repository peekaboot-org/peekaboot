package org.peekaboot.testingapp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * A demo container started without its secrets fails to connect rather than falling back to a dev password.
 * Assumes this machine has no {@code /run/secrets/app.datasource.inventory.password}, which the profile imports.
 */
class DemoProfileSecretsTest {

    @TempDir
    Path tempDir;

    @Test
    void withoutSecretsTheInventoryPasswordIsEmptyNotTheDevDefault() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(EmptyConfig.class)
                .profiles("demo")
                .web(WebApplicationType.NONE)
                .run("--logging.file.name=" + tempDir.resolve("demo.log"))) {
            Environment environment = context.getEnvironment();

            assertThat(environment.getProperty("app.datasource.inventory.password"))
                    .isEmpty();
            assertThat(environment.getProperty("spring.datasource.password")).isEmpty();
        }
    }

    /** Nothing but the environment: the profile's configuration is under test, not the beans it feeds. */
    @Configuration(proxyBeanMethods = false)
    static class EmptyConfig {}
}
