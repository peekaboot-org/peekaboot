package org.peekaboot.autoconfigure;

import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerTypePredicate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * An application's own handler mappings. Each finds every controller of the context, Peekaboot's too, and gets none
 * of the interceptors that Spring MVC's configurers register.
 */
final class SecondHandlerMapping {

    static final String PREFIX = "/v2";

    private SecondHandlerMapping() {}

    /** Serves every controller under a prefix as well. */
    @Configuration(proxyBeanMethods = false)
    static class Prefixed {

        @Bean
        RequestMappingHandlerMapping prefixedHandlerMapping() {
            RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
            mapping.setOrder(1);
            mapping.setPathPrefixes(Map.of(PREFIX, HandlerTypePredicate.forAnyHandlerType()));
            return mapping;
        }
    }

    /** Answers ahead of Spring MVC's own mapping, at the same paths. */
    @Configuration(proxyBeanMethods = false)
    static class Ahead {

        @Bean
        RequestMappingHandlerMapping handlerMappingAhead() {
            RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
            mapping.setOrder(-1);
            return mapping;
        }
    }
}
