package org.peekaboot.backend.systems.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class HttpServiceMatcherTest {

    private static HttpService service(String key, String url) {
        java.net.URI uri = java.net.URI.create(url);
        List<String> segments = uri.getPath() == null || uri.getPath().isEmpty()
                ? List.of()
                : List.of(uri.getPath().substring(1).split("/"));
        int port = uri.getPort() != -1 ? uri.getPort() : "https".equals(uri.getScheme()) ? 443 : 80;
        return new HttpService(
                key, uri.getScheme(), uri.getHost(), port, segments, uri.getScheme() + "://" + uri.getAuthority());
    }

    @Test
    void theLongestWholeSegmentPrefixWins() {
        HttpServiceMatcher matcher = new HttpServiceMatcher(List.of(
                service("app.payment.url", "http://127.0.0.1:18093/delay/0.8"),
                service("app.flaky.url", "http://127.0.0.1:18093/status/503"),
                service("app.any.url", "http://127.0.0.1:18093")));

        assertThat(matcher.match("http://127.0.0.1:18093/delay/0.8?x"))
                .map(HttpService::configKey)
                .contains("app.payment.url");
        assertThat(matcher.match("http://127.0.0.1:18093/status/503/more"))
                .map(HttpService::configKey)
                .contains("app.flaky.url");
        assertThat(matcher.match("http://127.0.0.1:18093/other"))
                .map(HttpService::configKey)
                .contains("app.any.url");
    }

    @Test
    void aPartialSegmentDoesNotMatch() {
        HttpServiceMatcher withoutCatchAll = new HttpServiceMatcher(List.of(service("app.api.url", "http://h/api")));
        HttpServiceMatcher withCatchAll = new HttpServiceMatcher(
                List.of(service("app.api.url", "http://h/api"), service("app.h.url", "http://h")));

        assertThat(withoutCatchAll.match("http://h/apis/1")).isEmpty();
        assertThat(withCatchAll.match("http://h/apis/1"))
                .map(HttpService::configKey)
                .contains("app.h.url");
    }

    @Test
    void aKeyWithoutPathCatchesTheRestOfItsHost() {
        HttpServiceMatcher matcher = new HttpServiceMatcher(List.of(service("app.h.url", "http://h:8080")));

        assertThat(matcher.match("http://h:8080/a/b/c")).isPresent();
        assertThat(matcher.match("http://h:8080")).isPresent();
        assertThat(matcher.match("http://h:8081/a")).isEmpty();
        assertThat(matcher.match("http://other:8080/a")).isEmpty();
    }

    @Test
    void hostComparesIgnoringCaseAndDefaultPortsMatch() {
        HttpServiceMatcher matcher = new HttpServiceMatcher(List.of(service("app.h.url", "https://H.example")));

        assertThat(matcher.match("https://h.example:443/x")).isPresent();
        assertThat(matcher.match("https://H.EXAMPLE/x")).isPresent();
        assertThat(matcher.match("http://h.example/x")).isEmpty();
    }

    @Test
    void twoKeysWithOneUrlGiveTheCallsToTheFirstByName() {
        HttpServiceMatcher matcher = new HttpServiceMatcher(
                List.of(service("app.zeta.url", "http://h/x"), service("app.alpha.url", "http://h/x")));

        assertThat(matcher.match("http://h/x/1")).map(HttpService::configKey).contains("app.alpha.url");
    }

    @Test
    void aUrlWithoutAHostMatchesNothing() {
        HttpServiceMatcher matcher = new HttpServiceMatcher(List.of(service("app.h.url", "http://h")));

        assertThat(matcher.match("/relative/path")).isEmpty();
    }

    @Test
    void aMaskedUrlWithAnAtSignBeforeItsQueryMatchesNothing() {
        HttpServiceMatcher matcher = new HttpServiceMatcher(List.of(service("app.user.url", "http://user:12345")));

        assertThat(matcher.match("http://user:12345/x@host/path")).isEmpty();
    }

    @Test
    void originWritesTheDefaultPortOut() {
        assertThat(HttpServiceMatcher.origin("http://H.example/x?y=1")).isEqualTo("http://h.example:80");
        assertThat(HttpServiceMatcher.origin("https://h.example/x")).isEqualTo("https://h.example:443");
        assertThat(HttpServiceMatcher.origin("http://h.example:8080/x")).isEqualTo("http://h.example:8080");
    }

    @Test
    void originNamesAHostWithAnUnderscore() {
        assertThat(HttpServiceMatcher.origin("http://payment_service:8080/x?y=1"))
                .isEqualTo("http://payment_service:8080");
        assertThat(HttpServiceMatcher.origin("http://user:pw@payment_service/x"))
                .isEqualTo("http://payment_service:80");
    }

    @Test
    void originOfAnUnderscoreAuthorityThatIsNoHostNamesNothing() {
        assertThat(HttpServiceMatcher.origin("http://pay ment_service/x")).isNull();
        assertThat(HttpServiceMatcher.origin("http://payment_service:80a/x")).isNull();
        assertThat(HttpServiceMatcher.origin("http://payment_service:123456/x")).isNull();
    }

    @Test
    void anAtSignBeforeTheQueryOfAnUnderscoreHostNamesNothing() {
        HttpServiceMatcher matcher = new HttpServiceMatcher(List.of());

        assertThat(HttpServiceMatcher.origin("http://us_er:12345/x@host/path")).isNull();
        assertThat(matcher.match("http://us_er:12345/x@host/path")).isEmpty();
    }

    @Test
    void originIsAbsentWithoutAnHttpHost() {
        assertThat(HttpServiceMatcher.origin("/relative")).isNull();
        assertThat(HttpServiceMatcher.origin("ftp://h/x")).isNull();
    }

    @Test
    void originDropsUserinfo() {
        assertThat(HttpServiceMatcher.origin("http://user:pw@h/x")).isEqualTo("http://h:80");
    }

    @Test
    void originOfAnAtSignBeforeTheQueryNamesNoHost() {
        assertThat(HttpServiceMatcher.origin("http://user:12345/x@host/path")).isNull();
    }

    @Test
    void serviceNameDropsUrlSuffixesAndLeadingApp() {
        assertThat(HttpServiceMatcher.serviceName("app.payment-service.url")).isEqualTo("payment-service");
        assertThat(HttpServiceMatcher.serviceName("services.payment.base-url")).isEqualTo("payment");
        assertThat(HttpServiceMatcher.serviceName("app.shippingServiceUrl")).isEqualTo("shipping-service-url");
        assertThat(HttpServiceMatcher.serviceName("app.billing.baseUrl")).isEqualTo("billing");
        assertThat(HttpServiceMatcher.serviceName("app.url")).isEqualTo("app.url");
    }
}
