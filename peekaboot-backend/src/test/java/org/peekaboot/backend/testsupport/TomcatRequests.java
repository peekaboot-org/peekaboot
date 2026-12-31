package org.peekaboot.backend.testsupport;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.RequestFacade;

/** Requests as Tomcat hands them to an application, built from its own classes. */
public final class TomcatRequests {

    private TomcatRequests() {}

    /** What the application sees once RemoteIpValve has made {@code client} the request's address. */
    public static HttpServletRequest rewrittenByTheValve(String connection, String client) {
        org.apache.coyote.Request coyote = new org.apache.coyote.Request();
        coyote.peerAddr().setString(connection);
        Request request = new Request(null, coyote);
        request.setRemoteAddr(client);
        return new RequestFacade(request);
    }
}
