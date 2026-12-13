package org.peekaboot.petclinic;

import java.util.UUID;

import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The PostgreSQL the demo tests run against: the image from compose.yml, database and user as the demo expects. */
final class DemoPostgres {

	private DemoPostgres() {
	}

	static PostgreSQLContainer container() {
		return new PostgreSQLContainer(composeImage("postgres")).withDatabaseName("petclinic")
			.withUsername("petclinic")
			.withPassword(UUID.randomUUID().toString());
	}

	// compose.yml stays the one place the PostgreSQL version lives.
	private static String composeImage(String service) {
		YamlPropertiesFactoryBean compose = new YamlPropertiesFactoryBean();
		compose.setResources(new FileSystemResource("compose.yml"));
		return compose.getObject().getProperty("services." + service + ".image");
	}

}
