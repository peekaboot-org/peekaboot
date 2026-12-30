package org.peekaboot.backend.systems;

import io.micrometer.tracing.Span;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.analysis.DbSpans;
import org.peekaboot.backend.analysis.RootActionTypes;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.domain.trace.CallType;
import org.peekaboot.backend.domain.trace.RootActionType;
import org.peekaboot.backend.masking.MaskedSpanTags;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.SystemCall.Direction;
import org.peekaboot.backend.systems.SystemCall.Topic;
import org.peekaboot.backend.systems.config.HttpService;
import org.peekaboot.backend.systems.config.HttpServiceMatcher;
import org.peekaboot.backend.tracing.event.SpanData;
import org.peekaboot.backend.tracing.tags.CallTargetTags;
import org.peekaboot.backend.tracing.tags.DatabaseProductTag;
import org.peekaboot.backend.tracing.tags.HttpSpanTags;

/**
 * Tells which system a span called. The one classification behind the live counters, the stored counts and the
 * target a served span shows, so the three agree. Every value is read from the span's tags masked as they are served.
 */
public final class SpanSystems {

    private static final Pattern UUID_SHAPE =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private static final String MESSAGING_SYSTEM = "messaging.system";
    private static final String PEER_SERVICE = "peer.service";
    private static final String KAFKA = "kafka";
    private static final String KAFKA_PEER_PREFIX = "Apache Kafka: ";
    private static final String SQL_PRODUCT = "sql";
    private static final String POOL_TAG = "jdbc.datasource.pool";
    private static final String DATA_SOURCE_NAME_TAG = "jdbc.datasource.name";
    private static final String[] FULL_URL_TAGS = {"url.full", "http.url"};

    private final MaskingEngine masking;

    public SpanSystems(MaskingEngine masking) {
        this.masking = masking;
    }

    /** Null where the span calls no system: an incoming request, background work, app code, or a URL naming no host. */
    public @Nullable SystemCall of(SpanData span, CallType type, SystemConfiguration config) {
        Map<String, String> tags = span.tags() == null ? Map.of() : span.tags();
        MaskedSpanTags masked = new MaskedSpanTags(tags, masking);
        return switch (type) {
            case SQL -> sql(span, tags, masked, config);
            case DATA_STORE -> dataStore(span, tags, masked, config);
            case MESSAGING -> messaging(span, masked, config);
            case OUTGOING -> outgoing(span, masked, config);
            case INCOMING, BACKGROUND, APP_CODE -> null;
        };
    }

    /** A parentless maintenance root (pool upkeep, a Redis handshake) is no call the app made, so it is never counted. */
    public static boolean isUpkeep(SpanData span) {
        return RootActionTypes.of(span) == RootActionType.MAINTENANCE;
    }

    /** Failed with an exception, or, for an incoming request, by answering 5xx. */
    public static boolean failed(SpanData span) {
        return span.hasError() || (span.tags() != null && HttpSpanTags.isServerError(span.kind(), span.tags()));
    }

    private static SystemCall sql(
            SpanData span, Map<String, String> tags, MaskedSpanTags masked, SystemConfiguration config) {
        String dataSourceName = DbSpans.dataSourceName(tags);
        Optional<String> bean =
                Optional.ofNullable(config.dataSources()).flatMap(found -> found.beanFor(dataSourceName));
        String ownPool = tags.get(POOL_TAG) == null || DbSpans.isGeneratedPoolName(tags.get(POOL_TAG))
                ? null
                : masked.first(POOL_TAG);
        String database = databaseOf(masked);
        String product = masked.first(DatabaseProductTag.KEY, DbSpans.SYSTEM_NAME_TAG, DbSpans.LEGACY_SYSTEM_TAG);
        SystemKey key = bean.map(config.sqlKeyByBean()::get).orElseGet(() -> sqlKey(ownPool, database, product));
        SystemDetails seen = SystemDetails.empty()
                .withProduct(SystemNames.displayNameOrNull(product))
                .withDatabase(database)
                .withPool(ownPool)
                .withBean(bean.orElse(null))
                .withHosts(hostsOf(masked, tags, CallTargetTags.SERVER_ADDRESS, CallTargetTags.SERVER_PORT));
        boolean counted = DbSpans.isSqlQuery(span) || (DbSpans.isConnection(span) && span.hasError());
        return new SystemCall(key, seen, counted, failed(span), null);
    }

    private static SystemKey sqlKey(@Nullable String pool, @Nullable String database, @Nullable String product) {
        if (pool != null) {
            return SystemKey.sqlPool(pool);
        }
        if (database != null) {
            return SystemKey.sqlDatabase(database);
        }
        return SystemKey.sqlProduct(product == null ? SQL_PRODUCT : product.toLowerCase(Locale.ROOT));
    }

    /** The database's name; Boot's generated H2 name is a UUID and says nothing. */
    private static @Nullable String databaseOf(MaskedSpanTags masked) {
        String namespace = masked.first(CallTargetTags.DATABASE_NAMESPACE);
        if (namespace != null) {
            return namespace;
        }
        String named = masked.first(DATA_SOURCE_NAME_TAG);
        return named == null || UUID_SHAPE.matcher(named).matches() ? null : named;
    }

    private static SystemCall dataStore(
            SpanData span, Map<String, String> tags, MaskedSpanTags masked, SystemConfiguration config) {
        String system = masked.first(DbSpans.SYSTEM_NAME_TAG, DbSpans.LEGACY_SYSTEM_TAG);
        String product = system == null ? "store" : system.toLowerCase(Locale.ROOT);
        List<String> hosts = hostsOf(masked, tags, CallTargetTags.REDIS_PEER_ADDRESS, CallTargetTags.REDIS_PEER_PORT);
        if (hosts.isEmpty()) {
            hosts = hostsOf(masked, tags, CallTargetTags.SERVER_ADDRESS, CallTargetTags.SERVER_PORT);
        }
        Optional<RedisFactories.Factory> factory = DbSpans.isRedis(tags)
                ? RedisFactories.of(config.redisFactories(), config.redisFactoryBeans(), tags)
                : Optional.empty();
        SystemKey ownKey =
                hosts.isEmpty() ? SystemKey.storeProduct(product) : SystemKey.store(product, hosts.getFirst());
        SystemKey key = factory.map(RedisFactories.Factory::key)
                .or(() -> DeclaredStores.of(config.declared(), product, ownKey))
                .orElse(ownKey);
        SystemDetails seen = SystemDetails.empty()
                .withProduct(SystemNames.displayNameOrNull(system))
                .withHosts(hosts)
                .withBean(factory.map(RedisFactories.Factory::bean).orElse(null));
        return new SystemCall(key, seen, true, failed(span), null);
    }

    private static SystemCall messaging(SpanData span, MaskedSpanTags masked, SystemConfiguration config) {
        String system = masked.first(MESSAGING_SYSTEM);
        boolean kafka = KAFKA.equalsIgnoreCase(system);
        String clusterId = kafka ? clusterIdOf(masked.first(PEER_SERVICE)) : null;
        SystemKey key = kafka && config.onlyKafka() != null
                ? config.onlyKafka()
                : clusterId != null
                        ? SystemKey.kafkaCluster(clusterId)
                        : SystemKey.broker(system == null ? "messaging" : system.toLowerCase(Locale.ROOT));
        SystemDetails seen = SystemDetails.empty()
                .withProduct(SystemNames.displayNameOrNull(system))
                .withClusterId(clusterId);
        Span.Kind kind = span.kind();
        Topic topic =
                switch (kind) {
                    case PRODUCER -> topicOf(masked.first(CallTargetTags.MESSAGING_DESTINATION), Direction.SEND);
                    case CONSUMER ->
                        topicOf(
                                masked.first(CallTargetTags.MESSAGING_SOURCE, CallTargetTags.MESSAGING_DESTINATION),
                                Direction.RECEIVE);
                    case null, default -> null;
                };
        boolean counted = kind == Span.Kind.PRODUCER || kind == Span.Kind.CONSUMER;
        return new SystemCall(key, seen, counted, failed(span), topic);
    }

    private static @Nullable Topic topicOf(@Nullable String name, Direction direction) {
        return name == null ? null : new Topic(name, direction);
    }

    private static @Nullable String clusterIdOf(@Nullable String peerService) {
        return peerService != null && peerService.startsWith(KAFKA_PEER_PREFIX)
                ? peerService.substring(KAFKA_PEER_PREFIX.length())
                : null;
    }

    private @Nullable SystemCall outgoing(SpanData span, MaskedSpanTags masked, SystemConfiguration config) {
        String url = masked.first(FULL_URL_TAGS);
        if (url == null) {
            return null;
        }
        Optional<HttpService> service = config.http().match(url);
        if (service.isPresent()) {
            HttpService matched = service.get();
            SystemDetails seen =
                    SystemDetails.empty().withBaseUrl(matched.baseUrl()).withConfigKey(matched.configKey());
            return new SystemCall(SystemKey.httpKey(matched.configKey()), seen, true, failed(span), null);
        }
        String origin = HttpServiceMatcher.origin(url);
        return origin == null
                ? null
                : new SystemCall(
                        SystemKey.httpOrigin(origin),
                        SystemDetails.empty().withBaseUrl(origin),
                        true,
                        failed(span),
                        null);
    }

    /** The span's address and port as {@code host:port}, empty where it names no host. */
    private static List<String> hostsOf(
            MaskedSpanTags masked, Map<String, String> tags, String addressTag, String portTag) {
        String address = masked.first(addressTag);
        if (address == null || address.isBlank()) {
            return List.of();
        }
        return List.of(HostPorts.format(address, HostPorts.positivePort(tags.get(portTag))));
    }
}
