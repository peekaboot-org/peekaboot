package org.peekaboot.backend.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.config.ApiSecurityHeaders;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.problem.ApiProblem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Admits a request that carries Peekaboot's own credentials over HTTP Basic. The bare base path is
 * never challenged: a GET or HEAD there is redirected to the sign-in path, anything else gets a 401
 * without a challenge. Elsewhere, only the sign-in path and a request without fetch metadata get a
 * challenge. A browser's page load is sent to the sign-in path and its other requests are refused.
 */
public final class CredentialsAccess implements DashboardAccess {

    // the guard's logger, so the level an operator set for it still shows the rejected attempts
    private static final Logger log = LoggerFactory.getLogger(DashboardAuthenticationFilter.class);

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String CHALLENGE_HEADER = "WWW-Authenticate";
    private static final String CHALLENGE = "Basic realm=\"Peekaboot\", charset=\"UTF-8\"";
    private static final String FETCH_MODE_HEADER = "Sec-Fetch-Mode";
    private static final String NAVIGATE = "navigate";
    private static final String BASIC_PREFIX = "Basic ";
    private static final ApiProblem CHALLENGED = ApiProblem.unauthorized(
            "Peekaboot's dashboard and API need Peekaboot's own credentials, sent with HTTP Basic.");
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cc}");

    private final DashboardCredentials credentials;
    private final CredentialCache cache;
    private final DerivationGate gate;
    private final PeekabootPaths paths;
    private final AtomicBoolean shedLogged = new AtomicBoolean();

    public CredentialsAccess(DashboardCredentials credentials, CredentialCache cache, PeekabootPaths paths) {
        this(credentials, cache, new DerivationGate(DerivationGate.MAX_CONCURRENT), paths);
    }

    CredentialsAccess(
            DashboardCredentials credentials, CredentialCache cache, DerivationGate gate, PeekabootPaths paths) {
        this.credentials = credentials;
        this.cache = cache;
        this.gate = gate;
        this.paths = paths;
    }

    @Override
    public boolean admit(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String base = paths.basePath(request);
        String uri = request.getRequestURI();
        if (isBarePath(request)) {
            // never a challenge here, since a browser would scope that sign-in to the parent path
            if (isReadOnly(request)) {
                redirect(response, base + "/");
            } else {
                Refusals.answer(request, response, CHALLENGED);
            }
            return false;
        }
        String header = request.getHeader(AUTHORIZATION_HEADER);
        if (header != null && verify(header)) {
            return admitSignedIn(request, response, base, uri);
        }
        if (header != null) {
            logFailedVerification(request, header);
        }
        // the raw spelling, so the challenged URL's directory is the base itself
        if (uri.equals(base + "/")) {
            challenge(request, response);
        } else if (isPageLoad(request)) {
            redirect(response, base + "/?to=" + URLEncoder.encode(withQuery(request, uri), StandardCharsets.UTF_8));
        } else if (request.getHeader(FETCH_MODE_HEADER) != null) {
            // a challenge here would raise a dialog for every guarded script, or scope a POST's sign-in above the base
            Refusals.answer(request, response, CHALLENGED);
        } else {
            challenge(request, response);
        }
        return false;
    }

    // the browser sends the guard's credentials only under the dashboard, never with an app page
    @Override
    public boolean permitsExceptionDetail(HttpServletRequest request) {
        return false;
    }

    private boolean admitSignedIn(HttpServletRequest request, HttpServletResponse response, String base, String uri) {
        if (!uri.equals(base + "/")) {
            return true;
        }
        String returnPath = DashboardReturnPath.within(base, request.getParameter("to"));
        if (returnPath == null) {
            return true;
        }
        redirect(response, returnPath);
        return false;
    }

    /** On the mapped path, because Tomcat serves {@code /peekaboot;x} and {@code /peek%61boot} here too. */
    private boolean isBarePath(HttpServletRequest request) {
        return PeekabootPaths.BASE_PATH.equals(
                paths.pathWithinDispatcherServlet(PeekabootPaths.pathWithinApplication(request)));
    }

    private static boolean isReadOnly(HttpServletRequest request) {
        return "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
    }

    private static boolean isNavigation(HttpServletRequest request) {
        return NAVIGATE.equals(request.getHeader(FETCH_MODE_HEADER));
    }

    private static boolean isPageLoad(HttpServletRequest request) {
        return isReadOnly(request) && isNavigation(request);
    }

    private static String withQuery(HttpServletRequest request, String uri) {
        return request.getQueryString() == null ? uri : uri + "?" + request.getQueryString();
    }

    /** {@code setHeader} rather than {@code sendRedirect}, which may rewrite or absolutise the location. */
    private static void redirect(HttpServletResponse response, String location) {
        response.setStatus(HttpServletResponse.SC_FOUND);
        response.setHeader("Location", location);
        ApiSecurityHeaders.apply(response);
        response.setContentLength(0);
    }

    private boolean verify(String header) {
        if (cache.isKnownGood(header)) {
            return true;
        }
        Presented presented = parse(header);
        if (presented == null || !constantTimeEquals(credentials.username(), presented.username())) {
            return false;
        }
        return switch (gate.check(header, () -> credentials.passwordHash().matches(presented.password()))) {
            case MATCHED -> {
                cache.remember(header);
                yield true;
            }
            case REJECTED -> false;
            case SHED -> {
                logShedOnce();
                yield false;
            }
        };
    }

    /** Once, because every shed sign-in after the first says the same and an attacker sets the rate. */
    private void logShedOnce() {
        if (shedLogged.compareAndSet(false, true)) {
            log.warn(
                    "Peekaboot refused a sign-in unchecked because {} password checks were already running."
                            + " It logs this once.",
                    gate.maxConcurrent());
        }
    }

    private static @Nullable Presented parse(String header) {
        if (!header.regionMatches(true, 0, BASIC_PREFIX, 0, BASIC_PREFIX.length())) {
            return null;
        }
        String decoded;
        try {
            decoded = new String(
                    Base64.getDecoder()
                            .decode(header.substring(BASIC_PREFIX.length()).trim()),
                    StandardCharsets.UTF_8);
        } catch (IllegalArgumentException notBase64) {
            return null;
        }
        int separator = decoded.indexOf(':');
        if (separator < 0) {
            return null;
        }
        return new Presented(decoded.substring(0, separator), decoded.substring(separator + 1));
    }

    /** DEBUG: a mistyped password is routine, and an operator chasing a brute-force attempt can turn this logger up. */
    private static void logFailedVerification(HttpServletRequest request, String header) {
        Presented presented = parse(header);
        log.debug(
                "Rejected credentials for {} - presented username was {}",
                request.getRequestURI(),
                presented != null ? withoutControlCharacters(presented.username()) : "<unparseable>");
    }

    /** The client chooses the username, and a line break or an escape sequence in it would forge log lines. */
    private static String withoutControlCharacters(String presentedUsername) {
        return CONTROL_CHARACTERS.matcher(presentedUsername).replaceAll("?");
    }

    private record Presented(String username, String password) {}

    /** A 401 that tells the client how to sign in, see {@link Refusals#answer}. */
    private static void challenge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader(CHALLENGE_HEADER, CHALLENGE);
        Refusals.answer(request, response, CHALLENGED);
    }

    /**
     * Belt-and-braces over a value that is public anyway - the username is
     * {@code <application name>-admin}, visible by construction. {@link #verify} answers a wrong
     * username before it asks the {@link DerivationGate}, deliberately: that answer costs
     * microseconds rather than the ~100ms a right one takes, so a wrong username buys an attacker
     * neither a PBKDF2 derivation nor one of the gate's slots.
     */
    private static boolean constantTimeEquals(String expected, String presented) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8));
    }
}
