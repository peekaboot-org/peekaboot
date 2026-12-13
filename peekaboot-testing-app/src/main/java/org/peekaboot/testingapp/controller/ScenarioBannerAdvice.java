package org.peekaboot.testingapp.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.peekaboot.testingapp.showcase.Scenario;
import org.peekaboot.testingapp.showcase.ScenarioCatalogue;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.util.UrlPathHelper;

/** Gives every page the scenario it demonstrates, for the banner at its top. */
@ControllerAdvice(basePackages = "org.peekaboot.testingapp.controller")
class ScenarioBannerAdvice {

    private final ScenarioCatalogue catalogue;

    ScenarioBannerAdvice(ScenarioCatalogue catalogue) {

        this.catalogue = catalogue;
    }

    /** Matches the path the visitor asked for, so a forward keeps the banner of the page it started at. */
    @ModelAttribute("scenario")
    @Nullable
    Scenario scenario(HttpServletRequest request) {

        UrlPathHelper paths = UrlPathHelper.defaultInstance;
        String path = paths.getOriginatingRequestUri(request)
                .substring(paths.getOriginatingContextPath(request).length());
        return catalogue.forPage(path, request.getParameterMap()).orElse(null);
    }
}
