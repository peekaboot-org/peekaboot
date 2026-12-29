package org.peekaboot.backend.insights;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.FunctionTimer;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Timer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The cumulative readings of one tick. A meter is read once, so the series of a panel that
 * share a meter, such as a rate and an average, count the same events in a tick. Read
 * separately, an event landing between the two reads would reach the average one tick before the
 * rate.
 */
final class TickReadings {

    private final Map<Meter.Id, Double> counts = new HashMap<>();
    private final Map<Meter.Id, Double> totalTimes = new HashMap<>();

    /** How many events the meter has counted so far; NaN for a meter that does not count. */
    double count(Meter meter) {
        return counts.computeIfAbsent(meter.getId(), id -> cumulativeCount(meter));
    }

    /** The time or amount the meter has summed so far, in milliseconds for a timer; NaN for a meter without one. */
    double totalTime(Meter meter) {
        return totalTimes.computeIfAbsent(meter.getId(), id -> cumulativeTotal(meter));
    }

    private static double cumulativeCount(Meter meter) {
        return switch (meter) {
            case Counter counter -> counter.count();
            case FunctionCounter counter -> counter.count();
            case Timer timer -> timer.count();
            case FunctionTimer timer -> timer.count();
            case DistributionSummary summary -> summary.count();
            default -> Double.NaN;
        };
    }

    private static double cumulativeTotal(Meter meter) {
        return switch (meter) {
            case Timer timer -> timer.totalTime(TimeUnit.MILLISECONDS);
            case FunctionTimer timer -> timer.totalTime(TimeUnit.MILLISECONDS);
            case DistributionSummary summary -> summary.totalAmount();
            default -> Double.NaN;
        };
    }
}
