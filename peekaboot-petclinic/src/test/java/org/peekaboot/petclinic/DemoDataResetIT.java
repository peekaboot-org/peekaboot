package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.peekaboot.backend.tracing.RecordedTraces;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The reset fires on its own under Boot's scheduling auto-configuration, which the demo app also has. */
@Testcontainers
class DemoDataResetIT {

	@Container
	static final PostgreSQLContainer POSTGRES = DemoPostgres.container();

	@Test
	void theScheduledResetBuildsTheSeedInAnEmptyDatabase() {
		new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class,
					DemoDataResetAutoConfiguration.class))
			.withUserConfiguration(DatabaseConfiguration.class)
			.withPropertyValues("petclinic.demo.reset-cron=* * * * * *")
			.withInitializer(context -> context.getEnvironment().setActiveProfiles("demo"))
			.run(context -> {
				JdbcClient jdbc = JdbcClient.create(context.getBean(DataSource.class));
				await().atMost(Duration.ofSeconds(10))
					.ignoreExceptions()
					.untilAsserted(() -> assertThat(jdbc.sql("SELECT count(*) FROM owners").query(Integer.class).single())
						.isEqualTo(10));
			});
	}

	@Configuration(proxyBeanMethods = false)
	static class DatabaseConfiguration {

		@Bean
		DataSource dataSource() {
			return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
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
