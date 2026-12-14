package org.peekaboot.fixtures;

import jakarta.servlet.ServletException;
import org.peekaboot.testingapp.DigestFailure;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Fails with a message carrying {@code tag}, on routes only ErrorDigestIT calls, so the IT counts its own failures alone. */
@RestController
public class DigestFixtureController {

    public static final String PATH = "/fixtures/digest-failure";

    public static final String WRAPPED_PATH = "/fixtures/digest-failure-wrapped";

    @GetMapping(value = PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String fail(@RequestParam("tag") String tag) {
        throw DigestFailure.failure(tag);
    }

    /** The container logs the wrapped failure, the span records the wrapper, so the two name different types. */
    @GetMapping(value = WRAPPED_PATH, produces = MediaType.TEXT_PLAIN_VALUE)
    public String failWrapped(@RequestParam("tag") String tag) throws ServletException {
        throw new ServletException("digest fixture wrapper", DigestFailure.failure(tag));
    }
}
