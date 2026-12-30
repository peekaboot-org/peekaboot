package org.peekaboot.backend.systems;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** What is known about a system beyond its key. Every field may be absent. */
public record SystemDetails(
        @Nullable String product,
        @Nullable String database,
        @Nullable String schema,
        List<String> hosts,
        @Nullable String baseUrl,
        @Nullable String configKey,
        @Nullable String bean,
        @Nullable String pool,
        @Nullable String clusterId,
        List<String> bootstrapServers) {

    public SystemDetails {
        hosts = List.copyOf(hosts);
        bootstrapServers = List.copyOf(bootstrapServers);
    }

    public static SystemDetails empty() {
        return new SystemDetails(null, null, null, List.of(), null, null, null, null, null, List.of());
    }

    /** Each field of this, and where this has none, the field of {@code other}. */
    public SystemDetails orElse(SystemDetails other) {
        return new SystemDetails(
                present(product, other.product),
                present(database, other.database),
                present(schema, other.schema),
                hosts.isEmpty() ? other.hosts : hosts,
                present(baseUrl, other.baseUrl),
                present(configKey, other.configKey),
                present(bean, other.bean),
                present(pool, other.pool),
                present(clusterId, other.clusterId),
                bootstrapServers.isEmpty() ? other.bootstrapServers : bootstrapServers);
    }

    private static @Nullable String present(@Nullable String mine, @Nullable String other) {
        return mine != null ? mine : other;
    }

    public SystemDetails withProduct(@Nullable String product) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withDatabase(@Nullable String database) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withSchema(@Nullable String schema) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withHosts(List<String> hosts) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withBaseUrl(@Nullable String baseUrl) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withConfigKey(@Nullable String configKey) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withBean(@Nullable String bean) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withPool(@Nullable String pool) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withClusterId(@Nullable String clusterId) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }

    public SystemDetails withBootstrapServers(List<String> bootstrapServers) {
        return new SystemDetails(
                product, database, schema, hosts, baseUrl, configKey, bean, pool, clusterId, bootstrapServers);
    }
}
