package org.peekaboot.backend.mapper.trace;

import io.micrometer.tracing.Span;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.domain.health.DataSourceConnection;
import org.peekaboot.backend.domain.health.HealthConnection;
import org.peekaboot.backend.domain.health.RedisConnection;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.domain.trace.call.Attributed;
import org.peekaboot.backend.domain.trace.call.CallTarget;
import org.peekaboot.backend.domain.trace.call.DataStoreTarget;
import org.peekaboot.backend.domain.trace.call.MessagingTarget;
import org.peekaboot.backend.domain.trace.call.MessagingTarget.Direction;
import org.peekaboot.backend.domain.trace.call.Origin;
import org.peekaboot.backend.domain.trace.call.SqlTarget;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.tracing.store.TraceData;
import org.peekaboot.backend.tracing.tags.CallTargetTags;
import org.peekaboot.backend.tracing.tags.DatabaseProductTag;
import org.peekaboot.backend.tracing.tags.HttpSpanTags;

/**
 * What a span called, from its tags and, where a tag is missing and one configured source is unambiguous, from the
 * application's configuration. Every value says which of the two it came from.
 *
 * <p>The configuration is read through a {@link Lookup}, which a mapping creates once per served trace and which
 * reads each source at most once, and only for an SQL or data store span.
 */
public final class CallTargets {

    /** No configuration: a target holds only what the span's tags say. */
    public static final CallTargets NONE = new CallTargets(List::of, () -> null, () -> 0);

    private static final String SQL_COMPONENT = "db";
    private static final String REDIS_COMPONENT = "redis";

    private final Supplier<List<HealthConnectionSource>> sources;
    private final Supplier<@Nullable DataSourceMatcher> matcher;
    private final Supplier<Integer> redisConnectionFactories;

    /**
     * Every supplier is called lazily, so a source or matcher the application does not have is absent.
     * {@code redisConnectionFactories} counts every factory bean, including those no source describes.
     */
    public CallTargets(
            Supplier<List<HealthConnectionSource>> sources,
            Supplier<@Nullable DataSourceMatcher> matcher,
            Supplier<Integer> redisConnectionFactories) {
        this.sources = sources;
        this.matcher = matcher;
        this.redisConnectionFactories = redisConnectionFactories;
    }

    /** Reads the configuration once, on the first SQL or data store span that needs it. */
    Lookup lookup() {
        return new Lookup();
    }

    /** As {@link #lookup()}, but an earlier run's trace gets none: the configuration may have changed since it ran. */
    Lookup lookupFor(TraceData trace) {
        return trace.runEnded() ? NONE.lookup() : lookup();
    }

    final class Lookup {

        private final Map<String, Map<String, HealthConnection>> connectionsByComponent = new LinkedHashMap<>();
        private boolean dataSourcesRead;
        private DataSourceMatcher.@Nullable Resolved dataSources;
        private @Nullable Integer redisFactoryCount;

        /** Null where nothing about the call is known. */
        @Nullable
        CallTarget of(CallType type, Span.@Nullable Kind kind, Map<String, String> tags, MaskingEngine masking) {
            SpanTags served = new SpanTags(tags, masking);
            return switch (type) {
                case SQL -> sql(tags, served);
                case DATA_STORE -> dataStore(tags, served);
                case MESSAGING -> messaging(kind, served);
                case OUTGOING -> HttpSpanTags.describesHttpRequest(tags) ? HttpTargets.of(tags, masking) : null;
                case INCOMING, BACKGROUND, APP_CODE -> null;
            };
        }

        private @Nullable SqlTarget sql(Map<String, String> tags, SpanTags served) {
            Optional<String> bean = dataSources().flatMap(found -> found.beanFor(DbSpans.dataSourceName(tags)));
            DataSourceConnection configured = bean.map(
                            name -> connections(SQL_COMPONENT).get(name))
                    .filter(DataSourceConnection.class::isInstance)
                    .map(DataSourceConnection.class::cast)
                    .orElse(null);
            Attributed<String> system = firstOf(
                    fromSpan(SystemNames.displayNameOrNull(
                            served.first(DatabaseProductTag.KEY, DbSpans.SYSTEM_NAME_TAG, DbSpans.LEGACY_SYSTEM_TAG))),
                    fromConfiguration(SystemNames.displayNameOrNull(configured == null ? null : configured.product())));
            Attributed<List<String>> hosts = firstOf(
                    spanHosts(served.first(CallTargetTags.SERVER_ADDRESS), tags.get(CallTargetTags.SERVER_PORT)),
                    configured == null ? null : configuredHosts(configured.hosts()));
            Attributed<String> database = firstOf(
                    fromSpan(served.first(CallTargetTags.DATABASE_NAMESPACE)),
                    fromConfiguration(configured == null ? null : configured.database()));
            Attributed<String> dataSource = fromConfiguration(bean.orElse(null));
            return system == null && hosts == null && database == null && dataSource == null
                    ? null
                    : new SqlTarget(system, hosts, database, dataSource);
        }

        private @Nullable DataStoreTarget dataStore(Map<String, String> tags, SpanTags served) {
            Attributed<String> system = fromSpan(
                    SystemNames.displayNameOrNull(served.first(DbSpans.SYSTEM_NAME_TAG, DbSpans.LEGACY_SYSTEM_TAG)));
            Attributed<List<String>> hosts = firstOf(
                    spanHosts(
                            served.first(CallTargetTags.REDIS_PEER_ADDRESS), tags.get(CallTargetTags.REDIS_PEER_PORT)),
                    spanHosts(served.first(CallTargetTags.SERVER_ADDRESS), tags.get(CallTargetTags.SERVER_PORT)));
            Attributed<Integer> database = DbSpans.isRedis(tags) ? fromConfiguration(redisDatabase(tags)) : null;
            return system == null && hosts == null && database == null
                    ? null
                    : new DataStoreTarget(system, hosts, database);
        }

        /**
         * The index of the one Redis connection factory the span can have used, else null. A lone factory is the
         * one. Of several, it is the only one configured with the span's peer, and only while every factory is
         * described, since an undescribed one may share that peer. A cluster has no index.
         */
        private @Nullable Integer redisDatabase(Map<String, String> tags) {
            if (redisFactoryCount == null) {
                redisFactoryCount = redisConnectionFactories.get();
            }
            Map<String, HealthConnection> redis = connections(REDIS_COMPONENT);
            if (redis.size() != redisFactoryCount) {
                return null;
            }
            List<RedisConnection> candidates = redis.values().stream()
                    .filter(RedisConnection.class::isInstance)
                    .map(RedisConnection.class::cast)
                    .filter(connection -> redis.size() == 1 || hasPeer(connection, tags))
                    .toList();
            return candidates.size() == 1 ? candidates.getFirst().database() : null;
        }

        /** Compared literally: a factory's host name is not resolved, which would be network I/O while serving. */
        private boolean hasPeer(RedisConnection connection, Map<String, String> tags) {
            String address = tags.get(CallTargetTags.REDIS_PEER_ADDRESS);
            Integer port = positivePort(tags.get(CallTargetTags.REDIS_PEER_PORT));
            if (address == null) {
                address = tags.get(CallTargetTags.SERVER_ADDRESS);
                port = positivePort(tags.get(CallTargetTags.SERVER_PORT));
            }
            String peerAddress = address;
            Integer peerPort = port;
            return peerAddress != null
                    && peerPort != null
                    && connection.hosts().stream()
                            .anyMatch(host ->
                                    host.hostname().equalsIgnoreCase(peerAddress) && peerPort.equals(host.port()));
        }

        private @Nullable MessagingTarget messaging(Span.@Nullable Kind kind, SpanTags served) {
            Attributed<String> destination =
                    fromSpan(served.first(CallTargetTags.MESSAGING_DESTINATION, CallTargetTags.MESSAGING_SOURCE));
            Attributed<Direction> direction = fromSpan(
                    switch (kind) {
                        case PRODUCER -> Direction.SEND;
                        case CONSUMER -> Direction.RECEIVE;
                        case null, default -> null;
                    });
            return destination == null && direction == null ? null : new MessagingTarget(destination, direction);
        }

        private Map<String, HealthConnection> connections(String component) {
            return connectionsByComponent.computeIfAbsent(component, name -> {
                Map<String, HealthConnection> all = new LinkedHashMap<>();
                sources.get().stream()
                        .filter(source -> name.equals(source.component()))
                        .forEach(source -> all.putAll(source.connections()));
                return all;
            });
        }

        private Optional<DataSourceMatcher.Resolved> dataSources() {
            if (!dataSourcesRead) {
                DataSourceMatcher found = matcher.get();
                dataSources = found == null ? null : found.resolve();
                dataSourcesRead = true;
            }
            return Optional.ofNullable(dataSources);
        }
    }

    /**
     * A span's tag values masked as its served {@code tags} are, so a value hidden there is not shown here. A port is
     * read raw: it is served only once it parses as a number.
     */
    private record SpanTags(Map<String, String> tags, MaskingEngine masking) {

        /** The masked value of the first of {@code keys} that carries one. */
        @Nullable
        String first(String... keys) {
            for (String key : keys) {
                String value = tags.get(key);
                if (value != null) {
                    return masking.mask(key, value);
                }
            }
            return null;
        }
    }

    private static <T> @Nullable Attributed<T> fromSpan(@Nullable T value) {
        return value == null ? null : Attributed.fromSpan(value);
    }

    private static <T> @Nullable Attributed<T> fromConfiguration(@Nullable T value) {
        return value == null ? null : new Attributed<>(value, Origin.CONFIGURATION);
    }

    @SafeVarargs
    private static <T> @Nullable Attributed<T> firstOf(@Nullable Attributed<T>... candidates) {
        for (Attributed<T> candidate : candidates) {
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    /** A host from a span's address and port tags; a port that is no positive number (H2 says {@code -1}) is left out. */
    private static @Nullable Attributed<List<String>> spanHosts(@Nullable String address, @Nullable String port) {
        if (address == null || address.isBlank()) {
            return null;
        }
        return Attributed.fromSpan(List.of(hostAndPort(address, positivePort(port))));
    }

    private static @Nullable Integer positivePort(@Nullable String port) {
        if (port == null) {
            return null;
        }
        try {
            int number = Integer.parseInt(port);
            return number > 0 ? number : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static @Nullable Attributed<List<String>> configuredHosts(List<HealthConnection.Host> hosts) {
        return hosts.isEmpty()
                ? null
                : new Attributed<>(
                        hosts.stream()
                                .map(host -> hostAndPort(host.hostname(), host.port()))
                                .toList(),
                        Origin.CONFIGURATION);
    }

    private static String hostAndPort(String host, @Nullable Integer port) {
        String named = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        return port == null ? named : named + ":" + port;
    }
}
