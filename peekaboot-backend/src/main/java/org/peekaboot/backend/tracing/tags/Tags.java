package org.peekaboot.backend.tracing.tags;

import java.util.Map;
import java.util.OptionalInt;

/** The lookups every convention-aware tag reader shares. */
public final class Tags {

    private Tags() {}

    /** The value of the first of {@code keys} that carries one. */
    public static String first(Map<String, String> tags, String... keys) {
        for (String key : keys) {
            String value = tags.get(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** The integer {@code key} carries; empty where it carries none or something else. */
    public static OptionalInt integer(Map<String, String> tags, String key) {
        String value = tags.get(key);
        if (value == null) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(Integer.parseInt(value));
        } catch (NumberFormatException e) {
            return OptionalInt.empty();
        }
    }

    /** Whether any tag's key starts with one of {@code prefixes}, the way a tag family is recognised. */
    public static boolean anyKeyStartsWith(Map<String, String> tags, String... prefixes) {
        for (String key : tags.keySet()) {
            for (String prefix : prefixes) {
                if (key.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }
}
