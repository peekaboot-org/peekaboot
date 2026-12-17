package org.peekaboot.backend.masking;

import java.util.Set;

/**
 * What names the host where {@code peekaboot.insights.host-details.enabled} is false: the
 * environment variables and system properties that carry its name, its users, its paths and the
 * pid, and the health component and the meters that report its disk.
 */
public final class HostIdentity {

    /** Spring Boot's disk-space health indicator, whose details are the host's path and sizes. */
    public static final String DISK_SPACE_COMPONENT = "diskSpace";

    private static final String DISK_METER_PREFIX = "disk.";

    private static final Set<String> IDENTITY_KEYS = Set.of(
            "HOSTNAME",
            "HOST",
            "USER",
            "USERNAME",
            "LOGNAME",
            "HOME",
            "PWD",
            "OLDPWD",
            "COMPUTERNAME",
            "USERPROFILE",
            "USERDOMAIN",
            "user.name",
            "user.home",
            "user.dir",
            "os.version",
            "os.arch",
            "PID");

    private HostIdentity() {}

    /** Boot's {@code disk.free} and {@code disk.total}, which carry the host's path in a tag and its sizes as values. */
    public static boolean isHostMeter(String meterName) {
        return meterName.startsWith(DISK_METER_PREFIX);
    }

    /** An exact match: {@code JAVA_HOME} or {@code os.name} names no host. */
    public static boolean isIdentityKey(String key) {
        return IDENTITY_KEYS.contains(key);
    }
}
