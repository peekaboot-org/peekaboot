package org.peekaboot.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class DashboardReturnPathTest {

    private static final String BASE = "/ctx/app/peekaboot";

    @Test
    void acceptsAPathUnderTheBase() {
        assertThat(DashboardReturnPath.within(BASE, "/ctx/app/peekaboot/ui/dashboard/index.html"))
                .isEqualTo("/ctx/app/peekaboot/ui/dashboard/index.html");
        assertThat(DashboardReturnPath.within(BASE, "/ctx/app/peekaboot/api/traces?limit=5"))
                .isEqualTo("/ctx/app/peekaboot/api/traces?limit=5");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "/ctx/app/peekabootx/ui",
                "/ctx/app/other",
                "https://evil.example/ctx/app/peekaboot/",
                "//evil.example/ctx/app/peekaboot/",
                "/ctx/app/peekaboot//evil.example",
                "/ctx/app/peekaboot/\\evil",
                "/ctx/app/peekaboot/../../admin",
                "/ctx/app/peekaboot/%2e%2e/admin",
                "/ctx/app/peekaboot/%2E%2E/admin",
                "/ctx/app/peekaboot/..;/admin",
                "/ctx/app/peekaboot/ui#x",
                "/ctx/app/peekaboot/ui\nSet-Cookie: x",
                "/ctx/app/peekaboot/ui\u007f",
                "/ctx/app/peekaboot/a b",
            })
    void rejectsEverythingElse(@Nullable String candidate) {
        assertThat(DashboardReturnPath.within(BASE, candidate)).isNull();
    }

    /** Tomcat cannot write these into a Location header and sends the redirect without one. */
    @ParameterizedTest
    @ValueSource(strings = {"/ctx/app/peekaboot/\u0100", "/ctx/app/peekaboot/\u00e9", "/ctx/app/peekaboot/\ufffd"})
    void rejectsCharactersBeyondPrintableAscii(String candidate) {
        assertThat(DashboardReturnPath.within(BASE, candidate)).isNull();
    }
}
