package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ch.qos.logback.classic.Level;
import jakarta.servlet.RequestDispatcher;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.errorpage.PeekabootErrorExceptionResolver;
import org.peekaboot.backend.errorpage.PeekabootErrorView;
import org.peekaboot.backend.errorpage.PeekabootErrorViewResolver;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.security.DashboardAccess;
import org.peekaboot.backend.security.LoopbackOnlyAccess;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorMvcAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorViewResolver;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.boot.webmvc.error.ErrorAttributes;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.mvc.annotation.ResponseStatusExceptionResolver;
import org.springframework.web.servlet.view.BeanNameViewResolver;

/**
 * Peekaboot's page stands exactly where Boot's whitelabel page would: it takes the bean
 * name Boot's own view uses, under Boot's own conditions, so every error page an
 * application brings - a status template, an error template, its own view or controller -
 * wins without Peekaboot knowing about it. {@code peekaboot.error-page.override} is the
 * opt-out of that back-off: with it set, Peekaboot's page wins instead.
 */
class ErrorPageAutoConfigurationTest {

    /** The message of {@link #exceptionWithVendorFrame()} as the page marks it up. The failed path is {@code /boom} too. */
    private static final String MESSAGE_ON_THE_PAGE = ">boom<";

    // DispatcherServletAutoConfiguration for the DispatcherServletPath bean
    // ErrorMvcAutoConfiguration.ErrorPageCustomizer needs
    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    PeekabootPathsAutoConfiguration.class,
                    ErrorPageAutoConfiguration.class,
                    ErrorMvcAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class))
            .withPropertyValues("peekaboot.enabled=true");

    @Test
    void replacesTheWhitelabelPageWhenTheSwitchIsOn() {
        contextRunner.withPropertyValues("peekaboot.error-page.enabled=true").run(context -> {
            assertThat(context).hasBean("error");
            assertThat(context.getBean("error")).isInstanceOf(PeekabootErrorView.class);
            // proves the page is actually reachable: BeanNameViewResolver is what resolves "error" to this bean
            assertThat(context).hasSingleBean(BeanNameViewResolver.class);
            assertThat(context).doesNotHaveBean(PeekabootErrorViewResolver.class);
        });
    }

    /** One set of rules for both surfaces, so the page and the Logs tab cannot fold one trace two ways. */
    @Test
    void sharesOneStackTraceRulesBeanWithTheTraceService() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(PeekabootAutoConfiguration.class))
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .run(context -> assertThat(context).hasSingleBean(StackTraceRules.class));
    }

    /** One engine for the page and the dashboard, so both mask by the same rules. */
    @Test
    void sharesOneMaskingEngineWithTheDashboard() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(PeekabootAutoConfiguration.class))
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .run(context -> assertThat(context).hasSingleBean(MaskingEngine.class));
    }

    @Test
    void anApplicationsOwnStackTraceRulesReplaceTheResolvedOnes() {
        StackTraceRules own = new StackTraceRules(List.of("com.acme.vendor"), List.of());
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true")
                .withBean(StackTraceRules.class, () -> own)
                .run(context ->
                        assertThat(context.getBean(StackTraceRules.class)).isSameAs(own));
    }

    /**
     * A PeekabootErrorView bean existing proves nothing about what reached its constructor -
     * a typo in either property key would silently fall back to the built-in exclusion list
     * forever, with every other test here still green. Renders the page for real and checks
     * a frame that only the explicit property, not the default list, would fold.
     */
    @Test
    void resolvesTheExclusionListFromThePeekabootProperty() throws Exception {
        contextRunner
                .withPropertyValues(
                        "peekaboot.error-page.enabled=true",
                        "peekaboot.stack-trace.fold=true",
                        "peekaboot.stack-trace.exclude=com.acme.vendor")
                .run(context -> {
                    View view = context.getBean("error", View.class);

                    assertThat(rendered(view, errorDispatchOf(exceptionWithVendorFrame())))
                            .contains("<details class=\"pk-stack-trace__hidden\"");
                });
    }

    /**
     * The sibling of the previous test: {@code ExclusionPatterns.resolve} reads
     * {@code logging.exception-conversion-word} whenever {@code peekaboot.stack-trace.exclude}
     * is unset, and nothing else here pins that the key {@code ErrorPageAutoConfiguration} reads
     * is spelled correctly - a typo would fall back to the built-in list forever, silently,
     * exactly like a typo in the other property would.
     */
    @Test
    void resolvesTheExclusionListFromTheConversionWordWhereNoExplicitListIsSet() throws Exception {
        contextRunner
                .withPropertyValues(
                        "peekaboot.error-page.enabled=true",
                        "peekaboot.stack-trace.fold=true",
                        "logging.exception-conversion-word=%wEx{full, com.acme.vendor}")
                .run(context -> {
                    View view = context.getBean("error", View.class);

                    assertThat(rendered(view, errorDispatchOf(exceptionWithVendorFrame())))
                            .contains("<details class=\"pk-stack-trace__hidden\"");
                });
    }

    /**
     * Neither optional type is guaranteed on the classpath - Jersey is a servlet app with no
     * {@code DispatcherServlet} - and without a class-level guard, {@code @ConditionalOnWebApplication}
     * alone would still match, reaching the bean method and failing the host application's startup
     * outright. An {@code ErrorAttributes} bean is supplied here so that, absent the guard, the bean
     * would otherwise be created successfully - proving the back-off is the guard's doing.
     */
    @Test
    void backsOffWithoutDispatcherServletOnTheClasspath() {
        new WebApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader(DispatcherServlet.class))
                .withConfiguration(AutoConfigurations.of(ErrorPageAutoConfiguration.class))
                .withBean(ErrorAttributes.class, () -> mock(ErrorAttributes.class))
                .withPropertyValues("peekaboot.enabled=true", "peekaboot.error-page.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(PeekabootErrorView.class);
                });
    }

    /**
     * ErrorAttributes lives in the same optional dependency; absent, there is nothing to render
     * the page from. A stub bean of the filtered type isn't an option here - Mockito can't
     * subclass a type the context's own classloader has just been told to hide - so this is the
     * case a missing guard would leave with no {@code ErrorAttributes} bean of any kind, and the
     * bean method failing to resolve its parameter rather than backing off.
     */
    @Test
    void backsOffWithoutErrorAttributesOnTheClasspath() {
        new WebApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader(ErrorAttributes.class))
                .withConfiguration(AutoConfigurations.of(ErrorPageAutoConfiguration.class))
                .withPropertyValues("peekaboot.enabled=true", "peekaboot.error-page.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(PeekabootErrorView.class);
                });
    }

    @Test
    void leavesBootsWhitelabelPageAloneWithTheSwitchOff() {
        contextRunner.withPropertyValues("peekaboot.error-page.enabled=false").run(context -> {
            assertThat(context).hasBean("error");
            assertThat(context.getBean("error")).isNotInstanceOf(PeekabootErrorView.class);
        });
    }

    @Test
    void backsOffWithoutTheMasterSwitch() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ErrorPageAutoConfiguration.class))
                .withPropertyValues("peekaboot.error-page.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(PeekabootErrorView.class));
    }

    /** An application that turned the whitelabel page off did so to keep its own; Peekaboot respects that. */
    @Test
    void backsOffWhereTheApplicationDisabledTheWhitelabelPage() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "spring.web.error.whitelabel.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(PeekabootErrorView.class));
    }

    /** A templates/error.html is the application's own page; Boot skips its whitelabel view for it and so does Peekaboot. */
    @Test
    void backsOffWhereTheApplicationHasAnErrorTemplate() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "test.error-template=true")
                .run(context -> assertThat(context).doesNotHaveBean(PeekabootErrorView.class));
    }

    @Test
    void backsOffWhereTheApplicationDeclaresItsOwnErrorView() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true")
                .withUserConfiguration(OwnErrorView.class)
                .run(context -> assertThat(context.getBean("error")).isSameAs(OwnErrorView.VIEW));
    }

    /**
     * With the override on, Peekaboot resolves the page itself instead of filling Boot's
     * fallback slot, so none of the back-off conditions apply and no bean named {@code error}
     * is registered - an application {@code error} bean would clash on the name.
     */
    @Test
    void takesPrecedenceOverTheApplicationsOwnErrorViewWithTheOverrideOn() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .withUserConfiguration(OwnErrorView.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(ErrorViewResolver.class);
                    assertThat(context).hasSingleBean(PeekabootErrorViewResolver.class);
                    assertThat(context.getBean("error")).isSameAs(OwnErrorView.VIEW);
                });
    }

    /** The template condition gates the fallback path only; the override path registers regardless. */
    @Test
    void registersTheResolverWithAnErrorTemplatePresent() {
        contextRunner
                .withPropertyValues(
                        "peekaboot.error-page.enabled=true",
                        "peekaboot.error-page.override=true",
                        "test.error-template=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(ErrorViewResolver.class);
                    assertThat(context).hasSingleBean(PeekabootErrorViewResolver.class);
                });
    }

    /**
     * The override path resolves the page itself and never asks BeanNameViewResolver for a bean
     * named {@code error}, so the whitelabel switch that removes that resolver is irrelevant to it.
     */
    @Test
    void registersTheResolverWithTheWhitelabelPageDisabled() {
        contextRunner
                .withPropertyValues(
                        "peekaboot.error-page.enabled=true",
                        "peekaboot.error-page.override=true",
                        "spring.web.error.whitelabel.enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(ErrorViewResolver.class);
                    assertThat(context).hasSingleBean(PeekabootErrorViewResolver.class);
                });
    }

    /** The override is an opt-in on top of the page, never a way to turn the page on. */
    @Test
    void registersNothingWhereTheOverrideIsOnButThePageIsOff() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=false", "peekaboot.error-page.override=true")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(PeekabootErrorViewResolver.class);
                    assertThat(context.getBean("error")).isNotInstanceOf(PeekabootErrorView.class);
                });
    }

    /**
     * The two paths must be mutually exclusive; with nothing else suppressing the fallback
     * condition, only the override condition itself can keep it from registering alongside the
     * resolver.
     */
    @Test
    void registersOnlyTheResolverWithTheOverrideOn() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(PeekabootErrorViewResolver.class);
                    assertThat(context.getBean("error")).isNotInstanceOf(PeekabootErrorView.class);
                });
    }

    /** Pins that an explicit false behaves the same as leaving the override unset. */
    @Test
    void registersOnlyTheFallbackPathWithTheOverrideExplicitlyOff() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=false")
                .run(context -> {
                    assertThat(context.getBean("error")).isInstanceOf(PeekabootErrorView.class);
                    assertThat(context).doesNotHaveBean(PeekabootErrorViewResolver.class);
                });
    }

    /**
     * The MVC path registers alongside the ErrorViewResolver path, under the same condition:
     * it is what lets Peekaboot's page beat an application's own {@code @ControllerAdvice}.
     */
    @Test
    void registersTheExceptionResolverWithTheOverrideOn() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .run(context -> assertThat(context).hasSingleBean(PeekabootErrorExceptionResolver.class));
    }

    @Test
    void registersNoExceptionResolverWithTheOverrideOff() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=false")
                .run(context -> assertThat(context).doesNotHaveBean(PeekabootErrorExceptionResolver.class));
    }

    @Test
    void registersNoExceptionResolverWithTheOverrideUnset() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(PeekabootErrorExceptionResolver.class));
    }

    /** Boot hands this switch to Spring's own resolvers; Peekaboot's, which runs ahead of them, follows it too. */
    @Test
    void theExceptionResolverFollowsSpringMvcLogResolvedException() {
        contextRunner
                .withPropertyValues(
                        "peekaboot.error-page.enabled=true",
                        "peekaboot.error-page.override=true",
                        "spring.mvc.log-resolved-exception=true")
                .run(context -> {
                    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/missing");
                    request.addHeader("Accept", "text/html");
                    try (LogCapture statusLogs = LogCapture.attach(ResponseStatusExceptionResolver.class)) {
                        context.getBean(PeekabootErrorExceptionResolver.class)
                                .resolveException(
                                        request,
                                        new MockHttpServletResponse(),
                                        null,
                                        new ResponseStatusException(HttpStatus.NOT_FOUND));

                        assertThat(statusLogs.appender().list)
                                .singleElement()
                                .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
                    }
                });
    }

    /** The page in Boot's fallback slot asks the rule that keeps a client off the dashboard. */
    @Test
    void theFallbackPageKeepsExceptionDetailOnThisMachine() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true")
                .withBean(DashboardAccess.class, LoopbackOnlyAccess::new)
                .run(context -> assertKeepsExceptionDetailOnThisMachine(context.getBean("error", View.class)));
    }

    @Test
    void theOverridingPageKeepsExceptionDetailOnThisMachine() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .withBean(DashboardAccess.class, LoopbackOnlyAccess::new)
                .run(context -> assertKeepsExceptionDetailOnThisMachine(
                        context.getBean(PeekabootErrorViewResolver.class).view()));
    }

    /** The exception resolver renders inside the REQUEST dispatch, where the reason travels as the error message. */
    @Test
    void thePageThatBeatsAdviceKeepsExceptionDetailOnThisMachine() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .withBean(DashboardAccess.class, LoopbackOnlyAccess::new)
                .run(context -> {
                    PeekabootErrorExceptionResolver resolver = context.getBean(PeekabootErrorExceptionResolver.class);

                    assertThat(pageFor(resolver, "evil.example"))
                            .contains("pk-error__status")
                            .doesNotContain("gateway unreachable");
                    assertThat(pageFor(resolver, "localhost")).contains("gateway unreachable");
                });
    }

    /** An application that brings its own replaces Peekaboot's, like every other Peekaboot bean. */
    @Test
    void backsOffForAnApplicationsOwnExceptionResolver() {
        PeekabootErrorExceptionResolver own =
                new PeekabootErrorExceptionResolver(ownView(), new StaticMessageSource(), false);
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .withBean("ownExceptionResolver", PeekabootErrorExceptionResolver.class, () -> own)
                .run(context -> assertThat(context.getBean(PeekabootErrorExceptionResolver.class))
                        .isSameAs(own));
    }

    @Test
    void backsOffForAnApplicationsOwnViewResolver() {
        PeekabootErrorViewResolver own = new PeekabootErrorViewResolver(ownView());
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true", "peekaboot.error-page.override=true")
                .withBean("ownViewResolver", PeekabootErrorViewResolver.class, () -> own)
                .run(context -> assertThat(context.getBean(PeekabootErrorViewResolver.class))
                        .isSameAs(own));
    }

    /** The browser never sends the guard's credentials with an app page, so the guard leaves the exception off it. */
    @Test
    void thePageWithholdsExceptionDetailBehindTheGuard() {
        contextRunner
                .withPropertyValues("peekaboot.error-page.enabled=true")
                .withBean(DashboardAccess.class, GuardFixtures::access)
                .run(context -> {
                    MockHttpServletRequest request = errorDispatchOf(exceptionWithVendorFrame());
                    request.addHeader("Host", "localhost");

                    assertThat(rendered(context.getBean("error", View.class), request))
                            .contains("pk-error__status")
                            .doesNotContain("IllegalStateException", MESSAGE_ON_THE_PAGE, "com.acme.vendor");
                });
    }

    /** What the resolver answers a browser that asked {@code host} for a page whose handler gave up on its gateway. */
    private static String pageFor(PeekabootErrorExceptionResolver resolver, String host) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
        request.addHeader("Accept", "text/html");
        request.addHeader("Host", host);
        ModelAndView page = resolver.resolveException(
                request,
                new MockHttpServletResponse(),
                null,
                new ResponseStatusException(HttpStatus.BAD_GATEWAY, "gateway unreachable"));
        return rendered(page.getView(), request);
    }

    /**
     * The error dispatch of a request that failed with {@link #exceptionWithVendorFrame()},
     * rendered once for a browser that named another host and once for one on this machine.
     */
    private static void assertKeepsExceptionDetailOnThisMachine(View view) throws Exception {
        MockHttpServletRequest fromAnotherHost = errorDispatchOf(exceptionWithVendorFrame());
        fromAnotherHost.addHeader("Host", "evil.example");
        MockHttpServletRequest fromThisMachine = errorDispatchOf(exceptionWithVendorFrame());
        fromThisMachine.addHeader("Host", "localhost");

        assertThat(rendered(view, fromAnotherHost))
                .contains("pk-error__status")
                .doesNotContain("IllegalStateException", MESSAGE_ON_THE_PAGE, "com.acme.vendor");
        assertThat(rendered(view, fromThisMachine))
                .contains("IllegalStateException", MESSAGE_ON_THE_PAGE, "com.acme.vendor");
    }

    private static MockHttpServletRequest errorDispatchOf(Throwable failure) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setServletPath("/error");
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 500);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/boom");
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, failure);
        return request;
    }

    private static String rendered(View view, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        view.render(Map.of(), request, response);
        return response.getContentAsString();
    }

    private static PeekabootErrorView ownView() {
        return new PeekabootErrorView(
                new DefaultErrorAttributes(),
                new StackTraceRules(List.of(), List.of()),
                PeekabootPaths.defaults(),
                new MaskingEngine());
    }

    private static Throwable exceptionWithVendorFrame() {
        IllegalStateException exception = new IllegalStateException("boom");
        exception.setStackTrace(
                new StackTraceElement[] {new StackTraceElement("com.acme.vendor.Client", "call", "Client.java", 42)});
        return exception;
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnErrorView {

        static final View VIEW =
                (model, request, response) -> response.getWriter().write("the application's own page");

        @Bean(name = "error")
        View errorView() {
            return VIEW;
        }
    }
}
