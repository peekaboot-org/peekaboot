package org.peekaboot.benchmarks.jmh;

import jakarta.servlet.GenericServlet;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import java.io.Serial;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ServerHttpObservationFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

/**
 * PetClinic's owner search as a filter sees it: {@code GET /owners?lastName=Davis&page=1} with the headers a current
 * Firefox sends for a same-site link, and a chain down to a page that binds both parameters.
 */
final class OwnerSearch {

    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/owners");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain chain;

    OwnerSearch() throws NoSuchMethodException {
        request.setServletPath("/owners");
        request.setQueryString("lastName=Davis&page=1");
        request.addParameter("lastName", "Davis");
        request.addParameter("page", "1");
        request.addHeader("Host", "petclinic:8080");
        request.addHeader("User-Agent", "Mozilla/5.0 (X11; Linux x86_64; rv:146.0) Gecko/20100101 Firefox/146.0");
        request.addHeader("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        request.addHeader("Accept-Language", "en-US,en;q=0.5");
        request.addHeader("Accept-Encoding", "gzip, deflate, br, zstd");
        request.addHeader("Referer", "http://petclinic:8080/owners/find");
        request.addHeader("Connection", "keep-alive");
        request.addHeader("Cookie", "JSESSIONID=9A3C1F0E5B7D2468ACE13579BDF02468");
        request.addHeader("Upgrade-Insecure-Requests", "1");
        request.addHeader("Sec-Fetch-Dest", "document");
        request.addHeader("Sec-Fetch-Mode", "navigate");
        request.addHeader("Sec-Fetch-Site", "same-origin");

        OwnerPage page = new OwnerPage();
        chain = new MockFilterChain(page);
        // what Boot's ServerHttpObservationFilter and the DispatcherServlet leave on every request
        request.setAttribute(
                ServerHttpObservationFilter.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE,
                new ServerRequestObservationContext(request, response));
        request.setAttribute(
                HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE,
                new HandlerMethod(
                        page, OwnerPage.class.getMethod("service", ServletRequest.class, ServletResponse.class)));
    }

    /** A fresh response and chain for the next request. */
    void reset() {
        chain.reset();
        response.reset();
    }

    MockHttpServletRequest request() {
        return request;
    }

    MockHttpServletResponse response() {
        return response;
    }

    MockFilterChain chain() {
        return chain;
    }

    /** Stands in for the DispatcherServlet and the owner controller. */
    static final class OwnerPage extends GenericServlet {

        @Serial
        private static final long serialVersionUID = 1L;

        @Override
        public void service(ServletRequest request, ServletResponse response) throws IOException {
            String lastName = request.getParameter("lastName");
            String page = request.getParameter("page");
            response.setContentType("text/html;charset=UTF-8");
            response.getWriter()
                    .write("<html><body><h2>Owners</h2><p>" + lastName + ", page " + page + "</p></body></html>");
        }
    }
}
