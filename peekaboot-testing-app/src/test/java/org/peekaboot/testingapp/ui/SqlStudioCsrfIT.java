package org.peekaboot.testingapp.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Route;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.peekaboot.testingapp.CsrfChains;
import org.peekaboot.testingapp.CsrfChains.TokenKept;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** The SQL Studio tab in an application whose Spring Security protects every POST. */
@SpringBootTest(
        classes = {TestingApp.class, CsrfChains.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "peekaboot.sql-studio.enabled=true",
            // or Boot generates one and logs it
            "spring.security.user.password=unused"
        })
// not the test profile, which leaves Spring Security out
@ActiveProfiles(profiles = "security", inheritProfiles = false)
class SqlStudioCsrfIT extends PlaywrightTestBase {

    @ParameterizedTest
    @EnumSource
    void aStatementRunsWithTheApplicationsToken(TokenKept kept) {
        SqlStudioPage studio = openStudioBehind(kept);

        studio.run("select 42 as answer");
        assertThat(studio.cells()).containsExactly("42");

        studio.run("select 43 as answer");
        assertThat(studio.cells()).containsExactly("43");
    }

    @ParameterizedTest
    @EnumSource
    void aRefusedTokenIsNamedAsTheCause(TokenKept kept) {
        SqlStudioPage studio = openStudioBehind(kept);
        page.route("**/peekaboot/api/sql-studio/run", route -> {
            Map<String, String> headers = new HashMap<>(route.request().allHeaders());
            headers.keySet().removeIf(name -> name.endsWith("-token"));
            route.resume(new Route.ResumeOptions().setHeaders(headers));
        });

        studio.run("select 42 as answer");

        assertThat(page.textContent(SqlStudioPage.FAILURE)).contains("HTTP 403").contains("CSRF protection");
    }

    private SqlStudioPage openStudioBehind(TokenKept kept) {
        page.setExtraHTTPHeaders(Map.of(CsrfChains.HEADER, kept.name()));
        openDashboard("#sql-studio", Dashboard.tabReadySelector("sql-studio"));
        return new SqlStudioPage(page);
    }
}
