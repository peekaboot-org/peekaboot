package org.peekaboot.autoconfigure;

import jakarta.servlet.ServletContext;
import org.peekaboot.backend.masking.MaskingEngine;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one {@link MaskingEngine} every masking site injects: the dashboard's mappers and
 * services, the request capture, the lifecycle banner and the error page. Imported by each of those
 * auto-configurations rather than being one, so it exists wherever any of them runs, the
 * banner's plain non-web application and the capture without the actuator included. In a
 * servlet application the engine also masks the session id under the configured session
 * cookie name, which the container writes into URLs as a path parameter.
 */
@Configuration(proxyBeanMethods = false)
class MaskingConfiguration {

    /** Stateless once built, so one instance serves every site; a bean so each site injects it rather than building its own. */
    @Bean
    @ConditionalOnMissingBean
    public MaskingEngine peekabootMaskingEngine() {
        return new MaskingEngine();
    }

    /** Nested configurations register before the outer class's beans, so this one wins the missing-bean check. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class ServletMaskingConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public MaskingEngine peekabootMaskingEngine(ObjectProvider<ServletContext> servletContext) {
            ServletContext context = servletContext.getIfAvailable();
            return new MaskingEngine(
                    context == null ? null : context.getSessionCookieConfig().getName());
        }
    }
}
