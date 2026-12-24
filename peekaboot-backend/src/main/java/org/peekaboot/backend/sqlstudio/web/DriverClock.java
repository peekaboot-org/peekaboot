package org.peekaboot.backend.sqlstudio.web;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.osslabz.jdbc.DatabaseProduct;

/**
 * Whether a driver sends a time as the clock of the JVM, which is what a trace holds. MySQL's and MariaDB's can send
 * the clock of the zone their connection has instead.
 */
final class DriverClock {

    /** {@code propertiesTransform} names a class of Connector/J's that can set any of the others. */
    private static final String ZONE_KEY = "(?:connectionTimeZone|serverTimezone|timezone|propertiesTransform)";

    private static final Pattern ZONE_PROPERTY = Pattern.compile(ZONE_KEY, Pattern.CASE_INSENSITIVE);

    /** Wherever it stands in the URL, because Connector/J also takes a property inside the host. */
    private static final Pattern ZONE_IN_URL =
            Pattern.compile("(?<!\\w)" + ZONE_KEY + "\\s*=([^&,;()#]*)", Pattern.CASE_INSENSITIVE);

    private DriverClock() {}

    /** {@code properties} are what the pool hands the driver beside the URL. False where the URL leaves it open. */
    static boolean isTheJvms(DatabaseProduct product, String jdbcUrl, Properties properties) {
        return switch (product) {
            case UNKNOWN -> false;
            case MYSQL, MARIADB -> namesNoOtherZone(jdbcUrl) && namesNoOtherZone(properties);
            case POSTGRESQL, H2, HSQLDB, SQLITE, ORACLE, SQLSERVER, DERBY -> true;
        };
    }

    private static boolean namesNoOtherZone(String jdbcUrl) {
        String decoded;
        try {
            decoded = URLDecoder.decode(jdbcUrl, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return false;
        }
        Matcher zone = ZONE_IN_URL.matcher(decoded);
        return zone.results().allMatch(found -> isTheJvms(found.group(1)));
    }

    private static boolean namesNoOtherZone(Properties properties) {
        return properties.entrySet().stream()
                .filter(property ->
                        ZONE_PROPERTY.matcher(String.valueOf(property.getKey())).matches())
                .map(Map.Entry::getValue)
                .allMatch(zone -> isTheJvms(String.valueOf(zone)));
    }

    private static boolean isTheJvms(String zone) {
        return "LOCAL".equals(zone) || TimeZone.getDefault().getID().equals(zone);
    }
}
