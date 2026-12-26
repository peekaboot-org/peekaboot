package org.peekaboot.backend.mapper.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.peekaboot.backend.domain.trace.call.Attributed;
import org.peekaboot.backend.domain.trace.call.HttpTarget;
import org.peekaboot.backend.domain.trace.call.HttpTarget.Parameter;
import org.peekaboot.backend.masking.MaskingEngine;

class HttpTargetsTest {

    private static final String MASKED = MaskingEngine.MASK_LITERAL;
    private static final String TOKEN = "ghp_a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8";

    private final MaskingEngine masking = new MaskingEngine();

    /** The outgoing client span as measured under Micrometer conventions and, unchanged, under OTel on Boot 4.2.1. */
    private static Map<String, String> clientSpan(String url) {
        return Map.of(
                "http.url", url,
                "method", "GET",
                "uri", "/anything/profiles/{id}?email={email}",
                "client.name", "httpbin");
    }

    private HttpTarget targetOf(String url) {
        return HttpTargets.of(clientSpan(url), masking);
    }

    @Test
    void splitsAFullUrlIntoBaseUrlPathAndQuery() {
        HttpTarget target = targetOf("http://httpbin:8080/anything/profiles/42?a=1&b=2");

        assertThat(target.method()).isEqualTo(Attributed.fromSpan("GET"));
        assertThat(target.baseUrl()).isEqualTo(Attributed.fromSpan("http://httpbin:8080"));
        assertThat(target.path()).isEqualTo(Attributed.fromSpan("/anything/profiles/42"));
        assertThat(target.query().value()).containsExactly(new Parameter("a", "1"), new Parameter("b", "2"));
    }

    @Test
    void readsMethodFromEitherConvention() {
        Map<String, String> micrometer = Map.of("http.url", "http://h/p", "method", "POST");
        Map<String, String> otel = Map.of("http.url", "http://h/p", "http.request.method", "PUT");

        assertThat(HttpTargets.of(micrometer, masking).method().value()).isEqualTo("POST");
        assertThat(HttpTargets.of(otel, masking).method().value()).isEqualTo("PUT");
    }

    @Test
    void prefersUrlFullOverHttpUrl() {
        HttpTarget target = HttpTargets.of(
                Map.of("url.full", "http://full/p", "http.url", "http://other/q", "method", "GET"), masking);

        assertThat(target.baseUrl().value()).isEqualTo("http://full");
    }

    @Test
    void keepsAnOrderedRepeatedParameter() {
        HttpTarget target = targetOf("http://h/p?a=1&b=2&a=3");

        assertThat(target.query().value())
                .containsExactly(new Parameter("a", "1"), new Parameter("b", "2"), new Parameter("a", "3"));
    }

    @Test
    void showsAPercentEncodedValueDecodedAndAFlagWithAnEmptyValue() {
        HttpTarget target = targetOf("http://h/p?q=a%20b%26c&debug");

        assertThat(target.query().value()).containsExactly(new Parameter("q", "a b&c"), new Parameter("debug", ""));
    }

    @Test
    void ipv6HostKeepsItsBrackets() {
        HttpTarget target = targetOf("http://[::1]:8080/p");

        assertThat(target.baseUrl().value()).isEqualTo("http://[::1]:8080");
    }

    @Test
    void aMissingPortStaysMissing() {
        assertThat(targetOf("https://httpbin/p").baseUrl().value()).isEqualTo("https://httpbin");
    }

    @Test
    void aUrlWithoutAPathHasSlash() {
        HttpTarget target = targetOf("http://httpbin:8080");

        assertThat(target.baseUrl().value()).isEqualTo("http://httpbin:8080");
        assertThat(target.path().value()).isEqualTo("/");
    }

    @Test
    void anEmptyQueryIsNoQuery() {
        assertThat(targetOf("http://h/p?").query()).isNull();
        assertThat(targetOf("http://h/p").query()).isNull();
    }

    @Test
    void userinfoNeverAppears() {
        HttpTarget target = targetOf("http://user:pw@host/p?x=1");

        assertThat(target.baseUrl().value()).isEqualTo("http://host");
        assertThat(target.toString()).doesNotContain("pw").doesNotContain("user");
    }

    @Test
    void aSecretQueryValueIsMasked() {
        HttpTarget target = targetOf("http://h/p?token=abc&email=j@example.com&q=widgets");

        assertThat(target.query().value())
                .containsExactly(
                        new Parameter("token", MASKED),
                        new Parameter("email", "j@example.com"),
                        new Parameter("q", "widgets"));
        assertThat(target.toString()).doesNotContain("abc");
    }

    @ParameterizedTest
    @MethodSource("urlsWithASecret")
    void noFieldShowsWhatTheMaskedUrlTagHides(String url, List<String> secrets) {
        String tag = masking.mask("http.url", url);
        String served = String.valueOf(targetOf(url));

        for (String secret : secrets) {
            assertThat(tag).as("the tag hides it").doesNotContain(secret);
            assertThat(served).doesNotContain(secret);
        }
    }

    static Stream<Arguments> urlsWithASecret() {
        return Stream.of(
                Arguments.of("http://scott:tiger/7731@host/path", List.of("scott", "tiger", "7731")),
                Arguments.of("http://scott:tiger?7731@host/path", List.of("scott", "tiger", "7731")),
                Arguments.of("http://scott:tiger#7731@host/path", List.of("scott", "tiger", "7731")),
                Arguments.of("http://host/p?" + TOKEN, List.of(TOKEN)),
                Arguments.of("http://host/p?x=1&" + TOKEN, List.of(TOKEN)),
                Arguments.of("http://scott:tiger7731@host:8080/p?a=1", List.of("scott", "tiger7731")),
                Arguments.of("http://scott:ti@ger7731@host/p", List.of("scott", "ger7731")),
                Arguments.of("http://scott:tiger%2F7731@host/p", List.of("scott", "tiger")),
                Arguments.of("http://scott%40corp:tiger%407731@host/p", List.of("scott", "tiger")),
                Arguments.of("http://h/owners/11;jsessionid=9CFD71EF0A?a=1", List.of("9CFD71EF0A")),
                Arguments.of("http://h/repos/" + TOKEN + "/p", List.of(TOKEN)),
                Arguments.of("http://h/p?next=http://scott:tiger7731@inner/x", List.of("scott", "tiger7731")),
                Arguments.of("http://scott:tiger7731@[::1]:8080/p", List.of("scott", "tiger7731")),
                Arguments.of("http://h/p?token=tiger7731%zz", List.of("tiger7731")),
                Arguments.of("http://h/p?password=tiger7731&q=widgets", List.of("tiger7731")),
                Arguments.of("http://h/p?access_token=tiger7731", List.of("tiger7731")),
                Arguments.of("http://h/p?x=1&client_secret=tiger7731", List.of("tiger7731")),
                Arguments.of("http://h/p?q=" + TOKEN, List.of(TOKEN)));
    }

    @ParameterizedTest
    @MethodSource("maskedUrlParts")
    void servesWhatTheMaskedUrlTagShows(String url, HttpTarget expected) {
        assertThat(targetOf(url)).isEqualTo(expected);
    }

    static Stream<Arguments> maskedUrlParts() {
        return Stream.of(
                Arguments.of("http://scott:tiger/7731@host/path", get("http://host", "/path", null)),
                Arguments.of("http://scott:tiger?7731@host/path", get("http://host", "/path", null)),
                Arguments.of("http://scott:tiger#7731@host/path", get("http://host", "/path", null)),
                Arguments.of("http://host/p?" + TOKEN, get("http://host", "/p", query(MASKED, ""))),
                Arguments.of("http://host/p?x=1&" + TOKEN, get("http://host", "/p", query("x", "1", MASKED, ""))),
                Arguments.of("http://scott:tiger7731@host:8080/p?a=1", get("http://host:8080", "/p", query("a", "1"))),
                Arguments.of("http://scott:ti@ger7731@host/p", get("http://host", "/p", null)),
                Arguments.of("http://scott:tiger%2F7731@host/p", get("http://host", "/p", null)),
                Arguments.of("http://scott%40corp:tiger%407731@host/p", get("http://host", "/p", null)),
                Arguments.of("http://h/repos/" + TOKEN + "/p", get("http://h", "/repos/" + MASKED + "/p", null)),
                Arguments.of(
                        "http://h/p?next=http://scott:tiger7731@inner/x",
                        get("http://h", "/p", query("next", "http://" + MASKED + "@inner/x"))),
                Arguments.of("http://scott:tiger7731@[::1]:8080/p", get("http://[::1]:8080", "/p", null)),
                Arguments.of(
                        "http://h/p?password=tiger7731&q=widgets",
                        get("http://h", "/p", query("password", MASKED, "q", "widgets"))),
                Arguments.of("http://h/p?access_token=tiger7731", get("http://h", "/p", query("access_token", MASKED))),
                Arguments.of(
                        "http://h/p?x=1&client_secret=tiger7731",
                        get("http://h", "/p", query("x", "1", "client_secret", MASKED))),
                Arguments.of("http://h/p?q=" + TOKEN, get("http://h", "/p", query("q", MASKED))),
                // The tag hides the query behind the session id too.
                Arguments.of(
                        "http://h/owners/11;jsessionid=9CFD71EF0A?a=1",
                        get("http://h", "/owners/11;jsessionid=" + MASKED, null)),
                // The masked tag is a well-formed URL where the raw one was not.
                Arguments.of("http://h/p?token=tiger7731%zz", get("http://h", "/p", query("token", MASKED))));
    }

    private static HttpTarget get(String baseUrl, String path, Attributed<List<Parameter>> query) {
        return new HttpTarget(
                Attributed.fromSpan("GET"), Attributed.fromSpan(baseUrl), Attributed.fromSpan(path), query);
    }

    private static Attributed<List<Parameter>> query(String... namesAndValues) {
        List<Parameter> parameters = new ArrayList<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            parameters.add(new Parameter(namesAndValues[i], namesAndValues[i + 1]));
        }
        return Attributed.fromSpan(List.copyOf(parameters));
    }

    /** A name is shown decoded, so it is masked decoded, as a value is. */
    @Test
    void aPercentEncodedTokenAsAParameterNameIsMasked() {
        HttpTarget target = targetOf("http://h/p?x=1&" + TOKEN.replace("_", "%5F"));

        assertThat(target.query().value()).containsExactly(new Parameter("x", "1"), new Parameter(MASKED, ""));
    }

    @Test
    void aSessionIdInThePathIsMasked() {
        HttpTarget target = targetOf("http://h/owners/11;jsessionid=9CFD71EF?a=1");

        assertThat(target.path().value()).isEqualTo("/owners/11;jsessionid=" + MASKED);
        assertThat(target.toString()).doesNotContain("9CFD71EF");
    }

    @Test
    void aParameterWithoutANameIsLeftOut() {
        assertThat(targetOf("http://h/p?=x&a=1").query().value()).containsExactly(new Parameter("a", "1"));
    }

    @Test
    void aRelativeUrlHasNoBaseUrl() {
        HttpTarget target = targetOf("/anything/p?a=1");

        assertThat(target.baseUrl()).isNull();
        assertThat(target.path().value()).isEqualTo("/anything/p");
        assertThat(target.query().value()).containsExactly(new Parameter("a", "1"));
    }

    @Test
    void aSchemeRelativeUrlHasNoBaseUrl() {
        HttpTarget target = targetOf("//host/p?a=1");

        assertThat(target.baseUrl()).isNull();
        assertThat(target.path().value()).isEqualTo("/p");
    }

    @Test
    void garbageGivesNoValue() {
        assertThat(HttpTargets.of(Map.of("http.url", "not a url {id}"), masking))
                .isNull();
        assertThat(HttpTargets.of(Map.of("http.url", "garbage"), masking)).isNull();
        assertThat(HttpTargets.of(Map.of("http.url", "http://h/p?q=100%"), masking))
                .isNull();
        assertThat(HttpTargets.of(Map.of("http.url", "mailto:a@b.c"), masking)).isNull();
        assertThat(HttpTargets.of(Map.of(), masking)).isNull();
    }

    @Test
    void aMethodWithoutAUrlIsStillATarget() {
        HttpTarget target = HttpTargets.of(Map.of("method", "GET"), masking);

        assertThat(target.method().value()).isEqualTo("GET");
        assertThat(target.baseUrl()).isNull();
        assertThat(target.path()).isNull();
        assertThat(target.query()).isNull();
    }

    @Test
    void originIsSpanForEveryValue() {
        HttpTarget target = targetOf("http://httpbin:8080/p?a=1");

        assertThat(List.of(target.method(), target.baseUrl(), target.path(), target.query()))
                .extracting(Attributed::origin)
                .containsOnly(org.peekaboot.backend.domain.trace.call.Origin.SPAN);
    }
}
