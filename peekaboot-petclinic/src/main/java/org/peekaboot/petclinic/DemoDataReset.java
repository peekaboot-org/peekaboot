package org.peekaboot.petclinic;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.DatabasePopulatorUtils;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Puts the demo database back to PetClinic's seed, so text a visitor entered doesn't stay public. */
public class DemoDataReset {

	private static final Logger log = LoggerFactory.getLogger(DemoDataReset.class);

	private final DataSource dataSource;

	private final JdbcTemplate jdbc;

	private final TransactionTemplate transaction;

	public DemoDataReset(DataSource dataSource, PlatformTransactionManager transactionManager) {
		this.dataSource = dataSource;
		this.jdbc = new JdbcTemplate(dataSource);
		this.transaction = new TransactionTemplate(transactionManager);
	}

	@Scheduled(cron = "${petclinic.demo.reset-cron}")
	public void reset() {
		transaction.executeWithoutResult(status -> {
			// Upstream's seed only inserts what is missing, so the tables are emptied first.
			String tables = String.join(", ", jdbc.queryForList(
					"SELECT quote_ident(tablename) FROM pg_tables WHERE schemaname = current_schema()", String.class));
			if (!tables.isEmpty()) {
				jdbc.execute("TRUNCATE " + tables + " RESTART IDENTITY CASCADE");
			}
			DatabasePopulatorUtils.execute(new ResourceDatabasePopulator(new ClassPathResource("db/postgres/schema.sql"),
					new ClassPathResource("db/postgres/data.sql")), dataSource);
		});
		log.info("Reset the demo data to PetClinic's seed");
	}

}
