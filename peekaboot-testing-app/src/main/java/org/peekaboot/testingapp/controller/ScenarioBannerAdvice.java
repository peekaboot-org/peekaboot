package org.peekaboot.testingapp.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.util.UrlPathHelper;

/** Gives every page the scenario it demonstrates, for the banner at its top. */
@ControllerAdvice(
        basePackages = {
            "org.peekaboot.testingapp.controller",
            "org.peekaboot.testingapp.inventory",
            "org.peekaboot.testingapp.order",
            "org.peekaboot.testingapp.returns",
            "org.peekaboot.testingapp.tracking"
        })
class ScenarioBannerAdvice {

    private final ScenarioCatalogue catalogue;

    private final boolean bannerShown;

    ScenarioBannerAdvice(ScenarioCatalogue catalogue, @Value("${app.showcase.banner:true}") boolean bannerShown) {

        this.catalogue = catalogue;
        this.bannerShown = bannerShown;
    }

    /** Matches the path the visitor asked for, so a forward keeps the banner of the page it started at. */
    @ModelAttribute("scenario")
    @Nullable
    Scenario scenario(HttpServletRequest request) {

        if (!bannerShown) {
            return null;
        }
        UrlPathHelper paths = UrlPathHelper.defaultInstance;
        String path = paths.getOriginatingRequestUri(request)
                .substring(paths.getOriginatingContextPath(request).length());
        return catalogue.forPage(path, request.getParameterMap()).orElse(null);
    }
}
