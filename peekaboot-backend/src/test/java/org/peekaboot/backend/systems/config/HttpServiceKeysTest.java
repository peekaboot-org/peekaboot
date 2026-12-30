package org.peekaboot.backend.systems.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.masking.MaskingEngine;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class HttpServiceKeysTest {

    private static final MaskingEngine MASKING = new MaskingEngine();

    private static List<HttpService> read(Map<String, Object> properties) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("application", properties));
        return HttpServiceKeys.read(env, MASKING);
    }

    @Test
    void aUrlValuedKeyIsAService() {
        List<HttpService> services = read(Map.of("app.payment-service.url", "http://127.0.0.1:18093/delay/0.8"));

        assertThat(services).singleElement().satisfies(service -> {
            assertThat(service.configKey()).isEqualTo("app.payment-service.url");
            assertThat(service.baseUrl()).isEqualTo("http://127.0.0.1:18093");
            assertThat(service.host()).isEqualTo("127.0.0.1");
            assertThat(service.port()).isEqualTo(18093);
            assertThat(service.pathSegments()).containsExactly("delay", "0.8");
        });
    }

    @Test
    void aHostWithAnUnderscoreIsDeclaredAndMatched() {
        List<HttpService> services = read(Map.of("app.payment.url", "http://payment_service:8080/api"));

        assertThat(services).singleElement().satisfies(service -> {
            assertThat(service.host()).isEqualTo("payment_service");
            assertThat(service.port()).isEqualTo(8080);
            assertThat(service.baseUrl()).isEqualTo("http://payment_service:8080");
            assertThat(new HttpServiceMatcher(services).match("http://payment_service:8080/api/pay"))
                    .isPresent();
        });
    }

    @Test
    void userinfoBeforeAnUnderscoreHostIsDropped() {
        List<HttpService> services = read(Map.of("app.payment.url", "http://user:secret@payment_service/api"));

        assertThat(services).singleElement().satisfies(service -> {
            assertThat(service.baseUrl()).isEqualTo("http://payment_service");
            assertThat(service.baseUrl()).doesNotContain("user").doesNotContain("secret");
        });
    }

    @Test
    void placeholdersResolveThroughTheEnvironment() {
        List<HttpService> services = read(Map.of("BASE", "http://h:1", "app.a.url", "${BASE}/x"));

        assertThat(services)
                .filteredOn(service -> "app.a.url".equals(service.configKey()))
                .singleElement()
                .satisfies(service -> assertThat(service.baseUrl()).isEqualTo("http://h:1"));
    }

    @Test
    void aPathHoldingATokenStaysOffTheBaseUrlButStillMatches() {
        List<HttpService> services =
                read(Map.of("app.alerts.webhook-url", "https://hooks.example/services/T0/B0/s3cr3t"));
        HttpServiceMatcher matcher = new HttpServiceMatcher(services);

        assertThat(services)
                .singleElement()
                .satisfies(service -> assertThat(service.baseUrl()).isEqualTo("https://hooks.example"));
        assertThat(matcher.match("https://hooks.example/services/T0/B0/s3cr3t")).isPresent();
        assertThat(matcher.match("https://hooks.example/services/T0/B0/other")).isEmpty();
    }

    @Test
    void anUnresolvablePlaceholderIsSkipped() {
        assertThat(read(Map.of("app.a.url", "${NOWHERE}/x"))).isEmpty();
    }

    @Test
    void onlyHttpAndHttpsCount() {
        assertThat(read(Map.of(
                        "app.mail.url", "smtp://mail.example:25",
                        "app.db.url", "jdbc:postgresql://db/app",
                        "app.files.url", "ftp://files.example/x",
                        "app.empty.url", "")))
                .isEmpty();
    }

    @Test
    void peekabootServerManagementAndLoggingKeysAreSkipped() {
        assertThat(read(Map.of(
                        "peekaboot.dashboard.url", "http://h/a",
                        "server.error.path", "http://h/b",
                        "management.endpoint.url", "http://h/c",
                        "logging.file.url", "http://h/d")))
                .isEmpty();
    }

    @Test
    void systemPropertiesAndEnvironmentVariablesAreSkipped() {
        assertThat(System.getProperty("java.vendor.url")).startsWith("http");

        assertThat(HttpServiceKeys.read(new StandardEnvironment(), MASKING)).isEmpty();
    }

    @Test
    void userinfoNeverReachesAService() {
        List<HttpService> services = read(Map.of("app.a.url", "http://user:secret@h/x"));

        assertThat(services).singleElement().satisfies(service -> {
            assertThat(service.baseUrl()).isEqualTo("http://h");
            assertThat(service.toString()).doesNotContain("user").doesNotContain("secret");
        });
    }

    @Test
    void aMaskedQueryValueIsDropped() {
        List<HttpService> services = read(Map.of("app.a.url", "http://h/x?token=abc"));

        assertThat(services)
                .singleElement()
                .satisfies(service -> assertThat(service.baseUrl()).isEqualTo("http://h"));
    }

    @Test
    void aValueWithAnAtSignBeforeItsQueryNamesNoSystem() {
        assertThat(read(Map.of("app.a.url", "http://user:12345/x@host/path"))).isEmpty();
    }

    @Test
    void servicesComeSortedByKey() {
        List<HttpService> services = read(Map.of("app.b.url", "http://b", "app.a.url", "http://a"));

        assertThat(services).extracting(HttpService::configKey).containsExactly("app.a.url", "app.b.url");
    }
}
