package org.peekaboot.autoconfigure;

import org.peekaboot.backend.tracing.query.QueryDatabaseProductObservationFilter;
import org.peekaboot.backend.tracing.query.QueryParameterObservationFilter;
import org.peekaboot.backend.tracing.query.UnparsedQueryTextObservationFilter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Records every JDBC query's database product on its span, the masked text of a statement the instrumentation
 * could not parse, and its bind parameters only while {@code peekaboot.tracing.bind-parameters.enabled} is on;
 * Boot applies the filter beans to the registry itself.
 */
@AutoConfiguration
@ConditionalOnPeekabootTracing
@ConditionalOnClass(name = "net.ttddyy.observation.tracing.QueryContext")
public class QueryParameterAutoConfiguration {

    @Bean
    @ConditionalOnBooleanProperty(PeekabootPropertyKeys.TRACING_BIND_PARAMETERS_ENABLED)
    @ConditionalOnMissingBean
    public QueryParameterObservationFilter peekabootQueryParameterObservationFilter() {
        return new QueryParameterObservationFilter();
    }

    @Bean
    @ConditionalOnMissingBean
    public QueryDatabaseProductObservationFilter peekabootQueryDatabaseProductObservationFilter() {
        return new QueryDatabaseProductObservationFilter();
    }

    @Bean
    @ConditionalOnMissingBean
    public UnparsedQueryTextObservationFilter peekabootUnparsedQueryTextObservationFilter() {
        return new UnparsedQueryTextObservationFilter();
    }
}
