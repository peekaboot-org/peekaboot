package org.peekaboot.autoconfigure;

import org.peekaboot.backend.datasource.HikariPoolInfo;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one HikariPoolInfo the ready listener and SQL Studio share, so that what it warns about is logged once.
 * HikariCP is optional for Peekaboot; an application on another pool has no HikariDataSource class, and both must
 * then do without the pool. Named by string so this module needs no compile dependency on HikariCP either.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "com.zaxxer.hikari.HikariDataSource")
class HikariPoolInfoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public HikariPoolInfo peekabootHikariPoolInfo() {
        return new HikariPoolInfo();
    }
}
