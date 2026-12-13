package org.peekaboot.testingapp.showcase;

import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/** Redirects that name the request which sent the visitor, so the landing page can link its trace. */
@Component
public class OriginRedirects {

    private final CurrentTrace currentTrace;

    public OriginRedirects(CurrentTrace currentTrace) {

        this.currentTrace = currentTrace;
    }

    public String redirectTo(String path) {

        UriComponentsBuilder target = UriComponentsBuilder.fromPath(path);
        currentTrace.id().ifPresent(id -> target.queryParam("via", id));
        return "redirect:" + target.build().toUriString();
    }
}
