package org.peekaboot.benchmarks.report;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/** The few statistics the report needs, over small samples. */
final class Statistics {

    private Statistics() {}

    static double median(Collection<Double> values) {
        List<Double> sorted = values.stream().sorted().toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
    }

    /** Nearest-rank percentile, so the result is always one of the samples. */
    static double percentile(Collection<Double> values, double fraction) {
        List<Double> sorted = values.stream().sorted().toList();
        int rank = (int) Math.ceil(fraction * sorted.size());
        return sorted.get(Math.max(rank, 1) - 1);
    }

    /** (max - min) / median, the measure a repeat set is judged noisy by. */
    static double spread(Collection<Double> values) {
        double median = median(values);
        double range = values.stream().mapToDouble(Double::doubleValue).max().orElseThrow()
                - values.stream().mapToDouble(Double::doubleValue).min().orElseThrow();
        return range == 0 ? 0 : range / median;
    }

    static String fixed(double value, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", value);
    }

    static String signed(double value, int decimals) {
        return String.format(Locale.ROOT, "%+." + decimals + "f", value);
    }
}
