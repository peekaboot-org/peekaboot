package org.peekaboot.testingapp.integration;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;

/**
 * A real go-httpbin as the person page's profile service, wired into the context of a {@code @StartsContainers}
 * test class that implements this. JUnit, Testcontainers and Spring read the field and the method through the
 * interface.
 */
public interface ProfileServiceSidecar {

    @Container
    GenericContainer<?> HTTPBIN = httpbin();

    static GenericContainer<?> httpbin() {
        return new GenericContainer<>(TestImages.HTTPBIN)
                .withExposedPorts(8080)
                .waitingFor(Wait.forHttp("/status/200").forPort(8080));
    }

    static String httpbinUrl() {
        return "http://" + HTTPBIN.getHost() + ":" + HTTPBIN.getMappedPort(8080);
    }

    @DynamicPropertySource
    static void profileServiceOnHttpbin(DynamicPropertyRegistry registry) {
        registry.add("app.profile-service.url", ProfileServiceSidecar::httpbinUrl);
    }
}
