package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.RecordedTraces;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** A developer's own PostgreSQL, run with the {@code postgres} profile, must never be wiped. */
class DemoDataResetProfileTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(DemoDataResetAutoConfiguration.class))
		.withUserConfiguration(DatabaseConfiguration.class)
		.withPropertyValues("petclinic.demo.reset-cron=0 0 * * * *");

	@Test
	void theResetExistsUnderTheDemoProfile() {
		runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("postgres", "demo"))
			.run(context -> assertThat(context).hasSingleBean(DemoDataReset.class));
	}

	@Test
	void theResetIsAbsentUnderThePostgresProfileAlone() {
		runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("postgres"))
			.run(context -> assertThat(context).doesNotHaveBean(DemoDataReset.class));
	}

	@Configuration(proxyBeanMethods = false)
	static class DatabaseConfiguration {

		// Never connected to: the beans are only wired.
		@Bean
		DataSource dataSource() {
			return new DriverManagerDataSource("jdbc:postgresql://localhost/unused");
		}

		@Bean
		RecordedTraces recordedTraces() {
			return EmptyRecordedTraces.create();
		}

		@Bean
		DataSourceTransactionManager transactionManager(DataSource dataSource) {
			return new DataSourceTransactionManager(dataSource);
		}

	}

}
