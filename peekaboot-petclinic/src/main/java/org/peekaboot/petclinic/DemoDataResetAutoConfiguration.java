package org.peekaboot.petclinic;

import javax.sql.DataSource;

import org.peekaboot.backend.tracing.RecordedTraces;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

/** Only the {@code demo} profile resets data, so a developer's own PostgreSQL is never wiped. */
@AutoConfiguration
@Profile("demo")
@EnableScheduling
public class DemoDataResetAutoConfiguration {

	@Bean
	DemoDataReset demoDataReset(DataSource dataSource, PlatformTransactionManager transactionManager,
			RecordedTraces recordedTraces) {
		return new DemoDataReset(dataSource, transactionManager, recordedTraces);
	}

}
