package org.peekaboot.backend.systems;

import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.domain.health.HealthConnection;

/** Host and port as text, the way a system's hosts are shown. */
public final class HostPorts {

    private HostPorts() {}

    /** {@code host:port}, the host in brackets where it is an IPv6 literal, and no port where there is none. */
    public static String format(String host, @Nullable Integer port) {
        String named = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        return port == null ? named : named + ":" + port;
    }

    public static String format(HealthConnection.Host host) {
        return format(host.hostname(), host.port());
    }

    /** A port that is no positive number (H2 says {@code -1}) is none. */
    public static @Nullable Integer positivePort(@Nullable String port) {
        if (port == null) {
            return null;
        }
        try {
            int number = Integer.parseInt(port);
            return number > 0 ? number : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
