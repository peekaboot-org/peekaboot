package org.peekaboot.fixtures;

import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerTypePredicate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** A host with a handler mapping of its own, which serves every controller of the context under a prefix too. */
@Configuration(proxyBeanMethods = false)
public class SecondHandlerMappingConfig {

    public static final String PREFIX = "/v2";

    @Bean
    RequestMappingHandlerMapping prefixedHandlerMapping() {
        RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
        mapping.setOrder(1);
        mapping.setPathPrefixes(Map.of(PREFIX, HandlerTypePredicate.forAnyHandlerType()));
        return mapping;
    }
}
