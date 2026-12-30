package org.peekaboot.backend.systems;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.datasource.DataSourceMatcher;
import org.peekaboot.backend.systems.config.HttpServiceMatcher;

/**
 * What span classification reads from the configuration of one run.
 *
 * @param declared every system the configuration names, each key once
 * @param dataSources the data source beans as they were read, null where the app has no DataSource
 * @param http the configured HTTP services
 * @param sqlKeyByBean the key of each declared SQL system, by its data source bean
 * @param redisFactories the Redis connection factories the configuration describes
 * @param redisFactoryBeans how many Redis connection factory beans the app has, described or not
 * @param onlyKafka the key of the one declared Kafka cluster, null for none or several
 */
public record SystemConfiguration(
        List<DeclaredSystem> declared,
        DataSourceMatcher.@Nullable Resolved dataSources,
        HttpServiceMatcher http,
        Map<String, SystemKey> sqlKeyByBean,
        List<RedisFactories.Factory> redisFactories,
        int redisFactoryBeans,
        @Nullable SystemKey onlyKafka) {

    /** No configuration: an ended run, or an app that is not ready yet. Spans are named from their tags alone. */
    public static final SystemConfiguration NONE =
            new SystemConfiguration(List.of(), null, new HttpServiceMatcher(List.of()), Map.of(), List.of(), 0, null);

    public SystemConfiguration {
        declared = List.copyOf(declared);
        sqlKeyByBean = Map.copyOf(sqlKeyByBean);
        redisFactories = List.copyOf(redisFactories);
    }
}
