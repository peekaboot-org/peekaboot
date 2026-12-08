package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

/**
 * What Peekaboot serves under {@code /peekaboot} through the real, auto-configured app, and
 * on what terms: JSON holding environment variables and captured headers must not be stored by
 * a proxy or the back-forward cache, nor content-sniffed (ApiSecurityHeadersInterceptor,
 * registered by PeekabootWebConfig for the API's handlers only - the dashboard's static
 * assets keep their own, revalidating cache policy), the UI says what it may load and that it
 * is not to be framed (UiSecurityHeadersInterceptor), and the assets themselves have to arrive
 * at all.
 */
class ApiHeadersIT extends TestingAppITBase {

    private static final String ASSET = "/peekaboot/ui/assets/components.css";

    @Test
    void apiResponsesAreNeitherStoredNorSniffed() {
        HttpHeaders headers = api.headersOf("/peekaboot/api/insights/config");

        assertThat(headers.getCacheControl()).isEqualTo("no-store");
        assertThat(headers.getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void dashboardAssetsKeepTheirRevalidatingCachePolicy() {
        HttpHeaders headers = api.headersOf("/peekaboot/ui/dashboard/index.html");

        assertThat(headers.getCacheControl()).isEqualTo("no-cache");
    }

    @Test
    void dashboardAssetsCarryTheUiSecurityHeaders() {
        HttpHeaders headers = api.headersOf("/peekaboot/ui/dashboard/index.html");

        assertThat(headers.getFirst("Content-Security-Policy"))
                .isEqualTo("default-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'none';"
                        + " form-action 'self'");
        assertThat(headers.getFirst("X-Frame-Options")).isEqualTo("DENY");
        assertThat(headers.getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    /**
     * An upgrade changes an asset's bytes but not its date: a reproducible build stamps every
     * build with one time, a container image with 1980. A cache revalidating on a date, however
     * recent, must get the asset again rather than a 304 that keeps the old version.
     */
    @Test
    void anAssetIsServedAgainWhateverDateTheCacheRevalidatesWith() {
        String now = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC));

        assertThat(api.withHeader("If-Modified-Since", now).statusOf(ASSET)).isEqualTo(HttpStatus.OK);
    }

    /** The bytes are the validator: the same bytes revalidate to a 304, and two different files never share one. */
    @Test
    void anAssetsEtagFollowsItsContent() {
        String etag = api.headersOf(ASSET).getETag();

        assertThat(etag).isNotBlank();
        assertThat(api.headersOf(ASSET).getETag()).isEqualTo(etag);
        assertThat(api.headersOf("/peekaboot/ui/assets/tokens.css").getETag()).isNotEqualTo(etag);
        assertThat(api.withHeader("If-None-Match", etag).statusOf(ASSET)).isEqualTo(HttpStatus.NOT_MODIFIED);
    }

    /**
     * The bundled webfont is the one asset under {@code /peekaboot/ui/**} that does not
     * revalidate. The toolbar is injected into every host-application page, so a revalidating
     * font would cost a conditional request per page load; the version sits in the file name,
     * which is what makes {@code immutable} true rather than merely convenient.
     */
    @Test
    void theBundledFontIsCachedForAYearWhileTheRestOfTheUiRevalidates() {
        HttpHeaders font = api.headersOf("/peekaboot/ui/vendor/geist/Geist-1.7.2.woff2");

        assertThat(font.getCacheControl()).isEqualTo("max-age=31536000, immutable");
        assertThat(api.headersOf("/peekaboot/ui/assets/tokens.css").getCacheControl())
                .as("the rest of the UI still revalidates")
                .isEqualTo("no-cache");
    }

    /**
     * The icon set is referenced only from CSS {@code url()} and {@code <link rel="icon">}, so a
     * path typo or a packaging change that stopped shipping binaries from the frontend module
     * would fail silently - no console error a UI test would notice, just a missing favicon and
     * an empty logo box.
     */
    @Test
    void iconAssetsAreServed() {
        for (String asset : List.of("favicon-16.png", "favicon-32.png", "logo-mark.png", "logo-mark-dark.png")) {
            assertThat(api.statusOf("/peekaboot/ui/assets/" + asset)).as(asset).isEqualTo(HttpStatus.OK);
        }
    }
}
