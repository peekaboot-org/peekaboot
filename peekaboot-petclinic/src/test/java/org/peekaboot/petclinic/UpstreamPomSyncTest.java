package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class UpstreamPomSyncTest {

	// Dependencies the wrapper adds on purpose; everything else must match upstream's main scope.
	static final Set<String> WRAPPER_ONLY = Set.of("org.peekaboot:peekaboot-spring-boot-starter",
			"org.springframework.boot:spring-boot-docker-compose");

	// Build-tool properties of upstream's own build, which the wrapper doesn't carry. java.version differs on purpose:
	// Peekaboot's classes need a newer Java than upstream's.
	static final Set<String> IGNORED_PROPERTIES = Set.of("java.version", "project.build.sourceEncoding",
			"project.reporting.outputEncoding", "project.build.outputTimestamp", "checkstyle.version", "jacoco.version",
			"libsass.version", "lifecycle-mapping", "maven-checkstyle.version", "nohttp-checkstyle.version",
			"spring-format.version");

	@Test
	void theWrapperDeclaresUpstreamsParentAndMainDependencies() {
		List<String> differences = PomDependencies.read(Path.of("pom.xml"))
			.differencesFrom(PomDependencies.read(Path.of("../spring-petclinic/pom.xml")), WRAPPER_ONLY, IGNORED_PROPERTIES);
		assertThat(differences).as("sync peekaboot-petclinic/pom.xml with spring-petclinic/pom.xml").isEmpty();
	}

	@Test
	void theBenchAppDeclaresUpstreamsParentAndMainDependencies() {
		List<String> differences = PomDependencies.read(Path.of("../peekaboot-benchmarks/overhead/app/pom.xml"))
			.differencesFrom(PomDependencies.read(Path.of("../spring-petclinic/pom.xml")), Set.of(),
					IGNORED_PROPERTIES);
		assertThat(differences).as("sync peekaboot-benchmarks/overhead/app/pom.xml with spring-petclinic/pom.xml")
			.isEmpty();
	}

}
