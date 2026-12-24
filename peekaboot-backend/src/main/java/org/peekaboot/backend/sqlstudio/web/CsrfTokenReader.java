package org.peekaboot.backend.sqlstudio.web;

/** Reads the application's own CSRF token. Doing so may create an HTTP session, so only a request for it does. */
@FunctionalInterface
public interface CsrfTokenReader {

    /** What runs without Spring Security. */
    CsrfTokenReader NONE = () -> CsrfResponse.NONE;

    /** The current request's. */
    CsrfResponse read();
}
