package org.peekaboot.backend.tracing.tags;

import java.util.Map;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;

/**
 * The keys a handler span carries where its model held a binding result with errors. Each list is
 * sorted and comma-joined. None of them carries a rejected value or a message.
 */
public final class ValidationTags {

    /** The names of the objects whose binding failed, such as {@code owner}. */
    public static final String OBJECTS = "peekaboot.validation.objects";

    /** The errors over every failed binding, summed. */
    public static final String ERROR_COUNT = "peekaboot.validation.error-count";

    /** The distinct fields an error names. */
    public static final String FIELDS = "peekaboot.validation.fields";

    /** The distinct error codes, such as {@code NotBlank} or {@code typeMismatch}. */
    public static final String CODES = "peekaboot.validation.codes";

    private ValidationTags() {}

    /** The error count a span's tags carry; empty where they carry none. */
    public static OptionalInt errorCount(@Nullable Map<String, String> tags) {
        return tags == null ? OptionalInt.empty() : Tags.integer(tags, ERROR_COUNT);
    }
}
