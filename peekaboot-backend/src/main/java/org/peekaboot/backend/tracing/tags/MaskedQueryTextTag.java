package org.peekaboot.backend.tracing.tags;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The keys Peekaboot puts on a query span whose statement it masks: {@link #KEY} where the instrumentation recorded
 * no text, {@link #MASKED_TO_THE_END_KEY} there and on a plain JDBC mode span whose {@code jdbc.query[N]} values it
 * masked in place.
 */
public final class MaskedQueryTextTag {

    /**
     * The statement as the application ran it, every string, number, hex and dollar-quoted literal replaced by
     * {@code ?}; a batch's statements joined the way {@code DbSpans.sql} joins them.
     */
    public static final String KEY = "peekaboot.db.query.text";

    /**
     * {@code true} on a span whose {@link #KEY}, or in plain JDBC mode one of its {@code jdbc.query[N]} values, could
     * be read only up to some point, everything after it masked as one {@code ?}; absent otherwise. Two such texts can
     * match without the statements matching.
     */
    public static final String MASKED_TO_THE_END_KEY = "peekaboot.db.query.masked-to-the-end";

    private MaskedQueryTextTag() {}

    /** Whether {@code tags} say that a part of the statement is missing from its text. */
    public static boolean isMaskedToTheEnd(@Nullable Map<String, String> tags) {
        return tags != null && "true".equals(tags.get(MASKED_TO_THE_END_KEY));
    }
}
