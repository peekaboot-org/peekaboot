package org.peekaboot.backend.systems;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** The named systems of one run, found by key or by name. */
public final class SystemCatalogue {

    private final List<CatalogueEntry> entries;
    private final Map<SystemKey, String> nameByKey = new HashMap<>();
    private final Map<String, SystemKey> keyByName = new HashMap<>();

    private SystemCatalogue(List<CatalogueEntry> entries) {
        this.entries = entries;
        for (CatalogueEntry entry : entries) {
            nameByKey.put(entry.key(), entry.name());
            keyByName.put(entry.name().toLowerCase(Locale.ROOT), entry.key());
        }
    }

    public static SystemCatalogue of(List<DeclaredSystem> declared, Map<SystemKey, SystemDetails> seen) {
        return new SystemCatalogue(SystemNaming.entries(declared, seen));
    }

    /** Sorted by kind, then name. */
    public List<CatalogueEntry> entries() {
        return entries;
    }

    public @Nullable String nameOf(SystemKey key) {
        return nameByKey.get(key);
    }

    /** The system with exactly this name, in any letter case. */
    public Optional<SystemKey> keyNamed(String name) {
        return Optional.ofNullable(keyByName.get(name.toLowerCase(Locale.ROOT)));
    }
}
