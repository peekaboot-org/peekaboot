package org.peekaboot.backend.config;

import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The request as the servlet container received it. */
public final class ContainerRequests {

    private ContainerRequests() {}

    private static final Logger LOG = LoggerFactory.getLogger(ContainerRequests.class);

    private static final List<String> FORWARDING_HEADERS = List.of("X-Forwarded-For", "Forwarded");

    private static final AtomicBoolean WARNED = new AtomicBoolean();

    /** Lets a test see the one warning again. */
    static void warnAgain() {
        WARNED.set(false);
    }

    /** One warning for the JVM, since a request that cannot be read once cannot be read on the next. */
    private static void warnOnce(String failure) {
        if (WARNED.compareAndSet(false, true)) {
            LOG.warn(
                    "Peekaboot: could not read the connection's address from Tomcat's request ({}); no caller address is recorded",
                    failure);
        }
    }

    /**
     * The request beneath every wrapper. A host that trusts forwarding headers wraps it in one that
     * answers with the address and host those headers claim and hides the headers, as Spring's
     * {@code ForwardedHeaderFilter} does.
     */
    public static HttpServletRequest received(HttpServletRequest request) {
        HttpServletRequest received = request;
        while (received instanceof ServletRequestWrapper wrapper
                && wrapper.getRequest() instanceof HttpServletRequest wrapped) {
            received = wrapped;
        }
        return received;
    }

    /** The connection's own address where the container exposes it, null where a rewritten one cannot be told apart. */
    public static @Nullable String peerAddress(HttpServletRequest request, Predicate<String> hidesHeader) {
        HttpServletRequest received = received(request);
        if (TomcatPeers.isTomcat(received)) {
            return TomcatPeers.peerAddressOf(received);
        }
        // a header still on the request means Jetty may have rewritten the address; Spring's filter removes it
        boolean maybeRewritten =
                FORWARDING_HEADERS.stream().anyMatch(name -> hidesHeader.test(name) && request.getHeader(name) != null);
        return maybeRewritten ? null : received.getRemoteAddr();
    }

    /** Tomcat is not a compile dependency of the host, so its request is read by name. */
    private static final class TomcatPeers {

        private static final String FACADE = "org.apache.catalina.connector.RequestFacade";

        private static final @Nullable Field FACADE_REQUEST = field();

        private static final @Nullable Method PEER_ADDRESS = method();

        static boolean isTomcat(HttpServletRequest request) {
            return FACADE.equals(request.getClass().getName());
        }

        static @Nullable String peerAddressOf(HttpServletRequest facade) {
            if (FACADE_REQUEST == null || PEER_ADDRESS == null) {
                warnOnce("its request class or field is not there");
                return null;
            }
            try {
                return (String) PEER_ADDRESS.invoke(FACADE_REQUEST.get(facade));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unreadable) {
                warnOnce(unreadable.toString());
                return null;
            }
        }

        // AvoidAccessibilityAlteration: the facade shows its request to no one but Tomcat
        @SuppressWarnings("PMD.AvoidAccessibilityAlteration")
        private static @Nullable Field field() {
            try {
                Field field = Class.forName(FACADE).getDeclaredField("request");
                field.setAccessible(true);
                return field;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError absent) {
                return null;
            }
        }

        private static @Nullable Method method() {
            try {
                return Class.forName("org.apache.catalina.connector.Request").getMethod("getPeerAddr");
            } catch (ReflectiveOperationException | LinkageError absent) {
                return null;
            }
        }
    }
}
