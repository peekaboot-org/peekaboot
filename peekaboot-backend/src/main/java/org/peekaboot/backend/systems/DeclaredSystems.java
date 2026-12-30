package org.peekaboot.backend.systems;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.systems.config.HttpService;
import org.peekaboot.backend.systems.config.HttpServiceMatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the systems the app is configured for, once, when the app is ready.
 *
 * <p>Nothing is read before that: the readers look at beans, and a span that finishes while the context is still
 * refreshing would otherwise create them early. Until then {@link #current()} is {@link SystemConfiguration#NONE}.
 */
public final class DeclaredSystems {

    private static final Logger log = LoggerFactory.getLogger(DeclaredSystems.class);

    private final Supplier<List<DeclaredSystemsReader>> readers;
    private final Supplier<@Nullable DataSourceMatcher> matcher;
    private final Supplier<List<HttpService>> http;
    private final Supplier<List<RedisFactories.Factory>> redisFactories;
    private final Supplier<Integer> redisFactoryBeans;

    private volatile boolean ready;
    private volatile @Nullable SystemConfiguration configuration;

    /** Every supplier is called lazily, once the app is ready, so a reader or source the app does not have is absent. */
    public DeclaredSystems(
            Supplier<List<DeclaredSystemsReader>> readers,
            Supplier<@Nullable DataSourceMatcher> matcher,
            Supplier<List<HttpService>> http,
            Supplier<List<RedisFactories.Factory>> redisFactories,
            Supplier<Integer> redisFactoryBeans) {
        this.readers = readers;
        this.matcher = matcher;
        this.http = http;
        this.redisFactories = redisFactories;
        this.redisFactoryBeans = redisFactoryBeans;
    }

    /** From now on {@link #current()} reads the configuration. */
    public void markReady() {
        ready = true;
    }

    public boolean isReady() {
        return ready;
    }

    public SystemConfiguration current() {
        if (!ready) {
            return SystemConfiguration.NONE;
        }
        SystemConfiguration read = configuration;
        if (read == null) {
            synchronized (this) {
                read = configuration;
                if (read == null) {
                    read = read();
                    configuration = read;
                }
            }
        }
        return read;
    }

    private SystemConfiguration read() {
        List<HttpService> services = guarded("the HTTP service keys", http, List.of());
        Map<SystemKey, DeclaredSystem> byKey = new LinkedHashMap<>();
        for (DeclaredSystemsReader reader : guarded("the system readers", readers, List.<DeclaredSystemsReader>of())) {
            guarded(reader.getClass().getSimpleName(), reader::read, List.<DeclaredSystem>of())
                    .forEach(system -> byKey.putIfAbsent(system.key(), system));
        }
        services.forEach(service -> {
            SystemKey key = SystemKey.httpKey(service.configKey());
            SystemDetails details =
                    SystemDetails.empty().withConfigKey(service.configKey()).withBaseUrl(service.baseUrl());
            byKey.putIfAbsent(key, new DeclaredSystem(key, details));
        });
        List<DeclaredSystem> declared = List.copyOf(byKey.values());
        return new SystemConfiguration(
                declared,
                guarded("the data sources", this::resolvedDataSources, null),
                new HttpServiceMatcher(services),
                sqlKeyByBean(declared),
                guarded("the Redis connection factories", redisFactories, List.of()),
                guarded("the Redis connection factory beans", redisFactoryBeans, 0),
                onlyKafka(declared));
    }

    private DataSourceMatcher.@Nullable Resolved resolvedDataSources() {
        DataSourceMatcher dataSourceMatcher = matcher.get();
        return dataSourceMatcher == null ? null : dataSourceMatcher.resolve();
    }

    /** One source that throws names nothing, so it cannot take the trace pages down or be re-read for every span. */
    private static <T> T guarded(String source, Supplier<T> read, T none) {
        try {
            return read.get();
        } catch (RuntimeException e) {
            log.warn(
                    "Peekaboot systems: could not read the systems {} declares ({}); it names none",
                    source,
                    e.toString());
            return none;
        }
    }

    private static Map<String, SystemKey> sqlKeyByBean(List<DeclaredSystem> declared) {
        Map<String, SystemKey> keys = new LinkedHashMap<>();
        for (DeclaredSystem system : declared) {
            String bean = system.details().bean();
            if (system.key().kind() == SystemKind.SQL && bean != null) {
                keys.put(bean, system.key());
            }
        }
        return keys;
    }

    private static @Nullable SystemKey onlyKafka(List<DeclaredSystem> declared) {
        List<SystemKey> kafka = new ArrayList<>();
        for (DeclaredSystem system : declared) {
            if (system.key().kind() == SystemKind.MESSAGING) {
                kafka.add(system.key());
            }
        }
        return kafka.size() == 1 ? kafka.getFirst() : null;
    }
}
