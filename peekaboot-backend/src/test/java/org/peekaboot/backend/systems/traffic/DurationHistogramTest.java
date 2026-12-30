package org.peekaboot.backend.systems.traffic;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DurationHistogramTest {

    private static DurationHistogram of(long... durationsMs) {
        DurationHistogram histogram = new DurationHistogram();
        for (long duration : durationsMs) {
            histogram.record(duration);
        }
        return histogram;
    }

    /** Buckets are 2^(1/4) apart, so the upper bound reads at most 19% above the real duration. */
    @Test
    void p95OfAHundredCallsIsTheBucketOfTheNinetyFifth() {
        DurationHistogram histogram = new DurationHistogram();
        for (int i = 0; i < 95; i++) {
            histogram.record(10);
        }
        for (int i = 0; i < 5; i++) {
            histogram.record(1000);
        }

        assertThat(histogram.p95Ms()).isBetween(10L, 12L);
    }

    @Test
    void anEmptyHistogramHasNoP95() {
        assertThat(new DurationHistogram().p95Ms()).isNull();
    }

    @Test
    void mergingAddsCounts() {
        DurationHistogram merged = of(10, 10);

        merged.add(of(5000, 5000, 5000));

        assertThat(merged.count()).isEqualTo(5);
        assertThat(merged.p95Ms()).isEqualTo(5000);
    }

    /** The bucket of 3000 ms reaches up to 3444 ms, which no call took. */
    @Test
    void p95NeverReadsAboveTheLongestCall() {
        assertThat(of(3000).p95Ms()).isEqualTo(3000);
    }

    @Test
    void aCallPastTheLastBucketReadsAsItself() {
        long fiveHours = 5L * 60 * 60 * 1000;

        assertThat(of(fiveHours).p95Ms()).isEqualTo(fiveHours);
    }

    @Test
    void zeroMillisecondsIsABucketOfItsOwn() {
        assertThat(of(0, 0, 0).p95Ms()).isZero();
    }

    /** A clock stepping back while a span ran gives it a negative duration, which counts as no time. */
    @Test
    void aNegativeDurationCountsAsZero() {
        assertThat(of(-5).p95Ms()).isZero();
    }

    /**
     * Powers of two sit on a bucket's upper bound, where a rounding error would move them one bucket up, to 19 ms.
     * The one longer call keeps the longest-call cap from hiding that.
     */
    @Test
    void aPowerOfTwoStaysInTheBucketItBounds() {
        DurationHistogram histogram = of(100);
        for (int i = 0; i < 19; i++) {
            histogram.record(16);
        }

        assertThat(histogram.p95Ms()).isEqualTo(16);
    }
}
