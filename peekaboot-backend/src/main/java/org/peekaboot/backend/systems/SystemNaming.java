package org.peekaboot.backend.systems;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.systems.config.HttpServiceMatcher;

/**
 * Gives every system of a run one name. Names come from the whole key set, so the order systems were seen never
 * matters: a clash extends every name it touches, none is left to whichever arrived first.
 */
final class SystemNaming {

    private static final String BOOT_DEFAULT_DATA_SOURCE = "dataSource";
    private static final String KAFKA = "Kafka";

    private record Name(String text, NamedFrom from) {
        Name extended(String suffix) {
            return new Name(text + " (" + suffix + ")", from);
        }
    }

    private SystemNaming() {}

    static List<CatalogueEntry> entries(List<DeclaredSystem> declared, Map<SystemKey, SystemDetails> seen) {
        Map<SystemKey, SystemDetails> details = new LinkedHashMap<>();
        declared.forEach(system -> details.merge(system.key(), system.details(), SystemDetails::orElse));
        seen.forEach((key, found) -> details.merge(key, found, SystemDetails::orElse));
        Set<SystemKey> declaredKeys = declared.stream().map(DeclaredSystem::key).collect(Collectors.toSet());
        Map<String, Long> declaredStoresByProduct = declared.stream()
                .filter(system -> system.key().kind() == SystemKind.DATA_STORE)
                .collect(Collectors.groupingBy(system -> productOf(system.details()), Collectors.counting()));
        long kafkaClusters = details.entrySet().stream()
                .filter(entry -> entry.getKey().kind() == SystemKind.MESSAGING)
                .filter(entry -> KAFKA.equalsIgnoreCase(entry.getValue().product()))
                .count();

        Map<SystemKey, Name> names = new HashMap<>();
        details.forEach((key, found) -> names.put(key, base(key, found, declaredStoresByProduct, kafkaClusters)));
        extendClashes(names, (key, name) -> distinctKinds(names, name) > 1 ? kindLabel(key.kind()) : null);
        extendClashes(names, (key, name) -> primaryHost(details.get(key)));
        extendClashes(names, (key, name) -> key.id());

        return details.entrySet().stream()
                .map(entry -> {
                    Name name = names.get(entry.getKey());
                    return new CatalogueEntry(
                            entry.getKey(),
                            name.text(),
                            name.from(),
                            entry.getValue(),
                            declaredKeys.contains(entry.getKey()));
                })
                .sorted(Comparator.comparing(
                                (CatalogueEntry entry) -> entry.key().kind())
                        .thenComparing(CatalogueEntry::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(CatalogueEntry::name)
                        .thenComparing(entry -> entry.key().id()))
                .toList();
    }

    private static Name base(
            SystemKey key, SystemDetails details, Map<String, Long> declaredStoresByProduct, long kafkaClusters) {
        return switch (key.kind()) {
            case SQL -> sql(details);
            case DATA_STORE -> dataStore(details, declaredStoresByProduct.getOrDefault(productOf(details), 0L));
            case MESSAGING -> messaging(details, kafkaClusters);
            case HTTP -> http(details);
            case MAIL -> new Name("SMTP " + mailHost(key, details), NamedFrom.HOST);
        };
    }

    private static Name sql(SystemDetails details) {
        if (details.pool() != null) {
            return new Name(details.pool(), NamedFrom.POOL);
        }
        if (details.bean() != null && !BOOT_DEFAULT_DATA_SOURCE.equals(details.bean())) {
            return new Name(details.bean(), NamedFrom.BEAN);
        }
        String database = details.database();
        if (database != null && !DbSpans.isGeneratedDatabaseName(database)) {
            return new Name(database, NamedFrom.DATABASE);
        }
        return new Name(details.product() == null ? kindLabel(SystemKind.SQL) : details.product(), NamedFrom.PRODUCT);
    }

    private static Name dataStore(SystemDetails details, long declaredOfProduct) {
        if (declaredOfProduct > 1 && details.bean() != null) {
            return new Name(details.bean(), NamedFrom.BEAN);
        }
        return new Name(productOf(details), NamedFrom.PRODUCT);
    }

    private static Name messaging(SystemDetails details, long kafkaClusters) {
        if (kafkaClusters > 1 && KAFKA.equalsIgnoreCase(details.product())) {
            if (details.clusterId() != null) {
                return new Name(details.clusterId(), NamedFrom.CLUSTER);
            }
            if (!details.bootstrapServers().isEmpty()) {
                return new Name(details.bootstrapServers().getFirst(), NamedFrom.BOOTSTRAP_SERVER);
            }
        }
        return new Name(
                details.product() == null ? kindLabel(SystemKind.MESSAGING) : details.product(), NamedFrom.PRODUCT);
    }

    private static Name http(SystemDetails details) {
        String configKey = details.configKey();
        if (configKey != null) {
            return new Name(HttpServiceMatcher.serviceName(configKey), NamedFrom.CONFIG_KEY);
        }
        String host = hostOfBaseUrl(details);
        return new Name(host == null ? kindLabel(SystemKind.HTTP) : host, NamedFrom.HOST);
    }

    private static @Nullable String hostOfBaseUrl(SystemDetails details) {
        String baseUrl = details.baseUrl();
        return baseUrl == null ? null : HttpServiceMatcher.hostLabel(baseUrl);
    }

    private static String mailHost(SystemKey key, SystemDetails details) {
        String hostPort = details.hosts().isEmpty()
                ? key.id().substring("smtp:".length())
                : details.hosts().getFirst();
        return HostPorts.hostOf(hostPort);
    }

    private static String productOf(SystemDetails details) {
        return details.product() == null ? kindLabel(SystemKind.DATA_STORE) : details.product();
    }

    private static @Nullable String primaryHost(SystemDetails details) {
        return details.hosts().isEmpty()
                ? hostOfBaseUrl(details)
                : details.hosts().getFirst();
    }

    private static String kindLabel(SystemKind kind) {
        return switch (kind) {
            case SQL -> "SQL";
            case DATA_STORE -> "Data store";
            case MESSAGING -> "Messaging";
            case HTTP -> "HTTP";
            case MAIL -> "Mail";
        };
    }

    private static long distinctKinds(Map<SystemKey, Name> names, Name name) {
        String clashing = name.text().toLowerCase(Locale.ROOT);
        return names.entrySet().stream()
                .filter(entry ->
                        entry.getValue().text().toLowerCase(Locale.ROOT).equals(clashing))
                .map(entry -> entry.getKey().kind())
                .distinct()
                .count();
    }

    /** Extends every name that more than one system holds, by what {@code suffix} says; null leaves it for the next rule. */
    private static void extendClashes(
            Map<SystemKey, Name> names, BiFunction<SystemKey, Name, @Nullable String> suffix) {
        Map<String, Long> holders = names.values().stream()
                .collect(Collectors.groupingBy(name -> name.text().toLowerCase(Locale.ROOT), Collectors.counting()));
        Map<SystemKey, Name> extended = new HashMap<>();
        names.forEach((key, name) -> {
            String extension = holders.get(name.text().toLowerCase(Locale.ROOT)) > 1 ? suffix.apply(key, name) : null;
            if (extension != null) {
                extended.put(key, name.extended(extension));
            }
        });
        names.putAll(extended);
    }
}
