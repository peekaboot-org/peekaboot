package org.peekaboot.backend.sqlstudio.web;

import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** Reads the token Spring Security's filter leaves on the request. The only class that names a Spring Security type. */
public final class SpringSecurityCsrfTokenReader implements CsrfTokenReader {

    /** Off the current request, for the reason {@code PeekabootApiController} gives. */
    @Override
    public CsrfResponse read() {
        Object attribute = RequestContextHolder.currentRequestAttributes()
                .getAttribute(CsrfToken.class.getName(), RequestAttributes.SCOPE_REQUEST);
        return attribute instanceof CsrfToken token
                ? new CsrfResponse(token.getHeaderName(), new Unlogged<>(token.getToken()))
                : CsrfResponse.NONE;
    }
}
