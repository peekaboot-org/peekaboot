package org.peekaboot.backend.systems.traffic;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Call durations in buckets 2^(1/4) apart, so a percentile read off a bucket's upper bound is at most 19% above
 * the real one. Bucket 0 holds 0 ms; the last holds everything past 2^24 ms. The counts grow only as far as the
 * longest bucket used, since most slots see a narrow band of durations. Not thread-safe.
 */
final class DurationHistogram {

    private static final int BUCKETS_PER_DOUBLING = 4;
    private static final int LAST_BOUNDED_BUCKET = 24 * BUCKETS_PER_DOUBLING;
    private static final long PERCENTILE = 95;
    private static final long PERCENT = 100;

    /** The longest whole-millisecond duration each bucket holds. */
    private static final long[] BUCKET_MAXIMUM = bucketMaxima();

    private long[] counts = new long[0];
    private long count;
    private long longest;

    /** A negative duration, from a clock stepping back while the span ran, lands in bucket 0. */
    void record(long durationMs) {
        int bucket = bucketOf(durationMs);
        if (bucket >= counts.length) {
            counts = Arrays.copyOf(counts, bucket + 1);
        }
        counts[bucket]++;
        count++;
        longest = Math.max(longest, durationMs);
    }

    /** Takes back one {@link #record}; the longest call stays, so p95 keeps within its bucket's bound. */
    void remove(long durationMs) {
        int bucket = bucketOf(durationMs);
        if (bucket < counts.length && counts[bucket] > 0) {
            counts[bucket]--;
            count--;
        }
    }

    void add(DurationHistogram other) {
        if (other.counts.length > counts.length) {
            counts = Arrays.copyOf(counts, other.counts.length);
        }
        for (int bucket = 0; bucket < other.counts.length; bucket++) {
            counts[bucket] += other.counts[bucket];
        }
        count += other.count;
        longest = Math.max(longest, other.longest);
    }

    long count() {
        return count;
    }

    /** The upper bound of the bucket holding the 95th percentile's rank, never above the longest call. */
    @Nullable
    Long p95Ms() {
        if (count == 0) {
            return null;
        }
        long rank = (PERCENTILE * count + PERCENT - 1) / PERCENT;
        long reached = 0;
        int bucket = 0;
        while (reached + counts[bucket] < rank) {
            reached += counts[bucket];
            bucket++;
        }
        return Math.min(BUCKET_MAXIMUM[bucket], longest);
    }

    /** The first bucket whose maximum reaches {@code duration}. */
    private static int bucketOf(long duration) {
        int low = 0;
        int high = BUCKET_MAXIMUM.length - 1;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (BUCKET_MAXIMUM[middle] >= duration) {
                high = middle;
            } else {
                low = middle + 1;
            }
        }
        return low;
    }

    /** Math.pow is exact where the power is a whole number, so each power of two bounds its own bucket. */
    private static long[] bucketMaxima() {
        long[] maxima = new long[LAST_BOUNDED_BUCKET + 2];
        for (int bucket = 1; bucket <= LAST_BOUNDED_BUCKET; bucket++) {
            maxima[bucket] = (long) Math.floor(Math.pow(2, (double) bucket / BUCKETS_PER_DOUBLING));
        }
        maxima[LAST_BOUNDED_BUCKET + 1] = Long.MAX_VALUE;
        return maxima;
    }
}
