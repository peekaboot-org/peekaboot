package org.peekaboot.backend.systems.traffic;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.peekaboot.backend.problem.ApiProblemException;

/**
 * The time a traffic count covers. The 15 minutes mirror Insights' default level. Each slot of a traffic key holds a
 * duration histogram, so the day is five-minute slots: a minute's slots would cost five times the memory.
 */
public enum TrafficWindow {
    LAST_15_MINUTES("15m", 10_000, 90),
    LAST_24_HOURS("24h", 300_000, 288),
    /** One slot as long as time itself, so it holds the whole run. */
    RUN("run", Long.MAX_VALUE, 1);

    private static final String PARAMETER = "window";

    private final String wireName;
    private final long slotMillis;
    private final int slots;

    TrafficWindow(String wireName, long slotMillis, int slots) {
        this.wireName = wireName;
        this.slotMillis = slotMillis;
        this.slots = slots;
    }

    @JsonValue
    public String wireName() {
        return wireName;
    }

    public long slotMillis() {
        return slotMillis;
    }

    public int slots() {
        return slots;
    }

    /** The window with this wire name; any other is refused as a bad {@code window} parameter. */
    public static TrafficWindow of(String wireName) {
        for (TrafficWindow window : values()) {
            if (window.wireName.equals(wireName)) {
                return window;
            }
        }
        String accepted = Arrays.stream(values()).map(TrafficWindow::wireName).collect(Collectors.joining(", "));
        throw ApiProblemException.badParameter(
                PARAMETER, "Unknown " + PARAMETER + " '" + wireName + "'. Accepted: " + accepted + ".");
    }
}
