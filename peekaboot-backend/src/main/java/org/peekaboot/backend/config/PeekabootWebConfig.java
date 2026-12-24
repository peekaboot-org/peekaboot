package org.peekaboot.backend.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import org.peekaboot.backend.controller.QueryParameterGuard;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.util.DigestUtils;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

public class PeekabootWebConfig implements WebMvcConfigurer {

    /**
     * The bundled webfont, matched ahead of the rest of the UI by being the more specific
     * pattern. The wildcards spell out a hyphen and a dotted version ahead of {@code .woff2}:
     * a year of immutable caching is only honest for a URL whose bytes cannot change, and what
     * guarantees that here is the upstream version in the file name. An unversioned face
     * dropped in beside them ({@code Geist-Italic.woff2}, say) does not match and revalidates
     * like the rest of the UI, as do the VERSION and licence files.
     *
     * <p>The file name has to come from a wildcard rather than be spelled out. Spring resolves
     * a resource against the part of the path its pattern matched with a wildcard, so naming
     * the files exactly leaves nothing to resolve and serves a 404.
     */
    private static final String FONT_PATTERN = PeekabootPaths.BASE_PATH + "/ui/vendor/geist/*-*.*.*.woff2";

    /** The dashboard's page, relative to {@link PeekabootPaths#BASE_PATH}. */
    private static final String DASHBOARD_INDEX = "ui/dashboard/index.html";

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // The dev toolbar rides on every page of the host application, so a font that
        // revalidated would cost a conditional request per page load. An upgrade changes the
        // URL instead of the bytes behind it, which is what the year below rests on.
        registry.addResourceHandler(FONT_PATTERN)
                .addResourceLocations("classpath:" + PeekabootPaths.CLASSPATH_ROOT + "/ui/vendor/geist/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).immutable());
        registry.addResourceHandler(PeekabootPaths.BASE_PATH + "/ui/**")
                .addResourceLocations("classpath:" + PeekabootPaths.CLASSPATH_ROOT + "/ui/")
                .setCacheControl(CacheControl.noCache())
                // A reproducible build gives every version one modification time, so only the bytes tell an upgrade
                // apart.
                .setUseLastModified(false)
                .setEtagGenerator(PeekabootWebConfig::contentEtag);
    }

    private static String contentEtag(Resource resource) {
        try (InputStream content = resource.getInputStream()) {
            return DigestUtils.md5DigestAsHex(content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Registered as a custom converter, which the builder places ahead of every converter
     * an application configures, so a Peekaboot type never reaches the application's own
     * JSON converter.
     */
    @Override
    public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
        builder.addCustomConverter(new PeekabootJsonMessageConverter());
    }

    /**
     * Relative targets, resolved by the browser against the URL it asked for: a context-relative
     * redirect carries the context path but not the DispatcherServlet's prefix, so it would leave
     * a dashboard under {@code spring.mvc.servlet.path} behind.
     */
    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        // the browser replaces the last segment of /peekaboot, so that target has to repeat it
        registry.addRedirectViewController(
                PeekabootPaths.BASE_PATH, PeekabootPaths.BASE_PATH.substring(1) + "/" + DASHBOARD_INDEX);
        registry.addRedirectViewController(PeekabootPaths.BASE_PATH + "/", DASHBOARD_INDEX);
    }

    /**
     * Bound to Peekaboot's handlers and to no path, since a host can serve them outside
     * {@code /peekaboot/**}. The API's headers go on first, so a refusal from the parameter
     * guard carries them too.
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(
                PeekabootHandlers.whereHandler(PeekabootHandlers::isApi, new ApiSecurityHeadersInterceptor()));
        // SQL Studio's controller turns requests away first, and the guard would read a form's body before that
        registry.addInterceptor(
                PeekabootHandlers.whereHandler(PeekabootHandlers::isPublishedApi, new QueryParameterGuard()));
        registry.addInterceptor(
                PeekabootHandlers.whereHandler(PeekabootHandlers::isUi, new UiSecurityHeadersInterceptor()));
    }
}
