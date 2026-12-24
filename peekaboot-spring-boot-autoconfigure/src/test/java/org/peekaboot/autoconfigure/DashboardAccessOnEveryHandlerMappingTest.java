package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.controller.PeekabootApiController;
import org.peekaboot.backend.domain.api.ApiDocument;
import org.peekaboot.backend.security.CredentialCache;
import org.peekaboot.backend.security.DashboardAuthenticationFilter;
import org.peekaboot.backend.security.DashboardCredentials;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.HandlerMapping;

/** The dashboard's access rule in front of an API route that a handler mapping of the application serves too. */
class DashboardAccessOnEveryHandlerMappingTest {

    private static final String FEATURES = "/peekaboot/api/features";

    @TempDir
    private Path storageDir;

    @ParameterizedTest
    @CsvSource({"/v2" + FEATURES, FEATURES})
    void theGuardChallengesWhateverMappingServesTheApi(String path) {
        runner("peekaboot.security.enabled=true").run(context -> {
            DashboardCredentials credentials = context.getBean(DashboardCredentials.class);

            MockHttpServletResponse challenged = answer(context, get(path));
            assertThat(challenged.getStatus()).isEqualTo(401);
            assertThat(challenged.getHeader("WWW-Authenticate")).startsWith("Basic realm=\"Peekaboot\"");
            assertThat(answer(
                                    context,
                                    get(path)
                                            .headers(headers -> headers.setBasicAuth(
                                                    credentials.username(), credentials.plaintext())))
                            .getStatus())
                    .isEqualTo(200);
        });
    }

    @ParameterizedTest
    @CsvSource({"/v2" + FEATURES, FEATURES})
    void aLocalRunAnswersThisMachineOnlyWhateverMappingServesTheApi(String path) {
        runner("peekaboot.security.enabled=false")
                .withInitializer(DetectedLaunches.as(LocalDevDetector.LaunchKind.LOCAL_DEV))
                .run(context -> {
                    MockHttpServletRequestBuilder request = get(path).header("Host", "localhost");

                    assertThat(answer(context, request.remoteAddress("10.0.0.9"))
                                    .getStatus())
                            .isEqualTo(403);
                    assertThat(answer(context, request.remoteAddress("127.0.0.1"))
                                    .getStatus())
                            .isEqualTo(200);
                });
    }

    /** It takes the place of Peekaboot's own, and its class is the application's. */
    @Test
    void theGuardChallengesForTheApplicationsSubclassOfAController() {
        runnerWithOneMapping("peekaboot.security.enabled=true")
                .withBean(ApplicationsApiController.class, PeekabootPaths.defaults())
                .run(context -> {
                    assertThat(context).hasSingleBean(PeekabootApiController.class);
                    DashboardCredentials credentials = context.getBean(DashboardCredentials.class);

                    MockHttpServletResponse challenged = answer(context, get("/peekaboot/api"));
                    MockHttpServletResponse signedIn = answer(
                            context,
                            get("/peekaboot/api")
                                    .queryParam("applications", "own")
                                    .headers(headers ->
                                            headers.setBasicAuth(credentials.username(), credentials.plaintext())));

                    assertThat(challenged.getStatus()).isEqualTo(401);
                    assertThat(signedIn.getStatus())
                            .as("the application may add a parameter")
                            .isEqualTo(200);
                    assertThat(signedIn.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
                });
    }

    /** Spring MVC leaves out an interceptor whose creation runs in a circle, without a word. */
    @Test
    void theCheckHoldsWhereTheApplicationsGuardNeedsTheHandlerMappings() {
        runner("peekaboot.security.enabled=true")
                .withUserConfiguration(GuardThatNeedsTheMappings.class)
                .run(context -> assertThat(
                                answer(context, get("/v2" + FEATURES)).getStatus())
                        .isEqualTo(401));
    }

    private WebApplicationContextRunner runner(String property) {
        return runnerWithOneMapping(property)
                .withUserConfiguration(SecondHandlerMapping.Prefixed.class, SecondHandlerMapping.Ahead.class);
    }

    private WebApplicationContextRunner runnerWithOneMapping(String property) {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DispatcherServletAutoConfiguration.class,
                        WebMvcAutoConfiguration.class,
                        PeekabootPathsAutoConfiguration.class,
                        PeekabootAutoConfiguration.class,
                        PeekabootStorageAutoConfiguration.class,
                        PeekabootSecurityAutoConfiguration.class))
                .withPropertyValues(
                        "peekaboot.enabled=true",
                        "peekaboot.storage.enabled=true",
                        "peekaboot.storage.dir=" + storageDir,
                        property);
    }

    private static MockHttpServletResponse answer(
            AssertableWebApplicationContext context, MockHttpServletRequestBuilder request) throws Exception {
        assertThat(context).hasNotFailed();
        return webAppContextSetup(context).build().perform(request).andReturn().getResponse();
    }

    static class ApplicationsApiController extends PeekabootApiController {

        ApplicationsApiController(PeekabootPaths paths) {
            super(ApiDocument.bundled(), paths);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class GuardThatNeedsTheMappings {

        @Bean
        FilterRegistrationBean<DashboardAuthenticationFilter> applicationsOwnGuard(
                DashboardCredentials credentials, @SuppressWarnings("unused") List<HandlerMapping> mappings) {
            return new FilterRegistrationBean<>(
                    new DashboardAuthenticationFilter(credentials, new CredentialCache(), PeekabootPaths.defaults()));
        }
    }
}
