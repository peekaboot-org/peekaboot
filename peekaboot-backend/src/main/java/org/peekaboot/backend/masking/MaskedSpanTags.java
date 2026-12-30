package org.peekaboot.backend.masking;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A span's tag values masked as its served {@code tags} are, so a value hidden there is not shown where a tag is
 * read for a name or a target. A port is read raw: it is served only once it parses as a number.
 */
public record MaskedSpanTags(Map<String, String> tags, MaskingEngine masking) {

    /** The masked value of the first of {@code keys} that carries one. */
    public @Nullable String first(String... keys) {
        for (String key : keys) {
            String value = tags.get(key);
            if (value != null) {
                return masking.mask(key, value);
            }
        }
        return null;
    }
}
