package org.peekaboot.petclinic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PomDependenciesTest {

	@TempDir
	Path dir;

	private static final String CAFFEINE = """
			<dependency>
			  <groupId>com.github.ben-manes.caffeine</groupId>
			  <artifactId>caffeine</artifactId>
			  <scope>runtime</scope>
			</dependency>""";

	private static final String BOOTSTRAP = """
			<dependency>
			  <groupId>org.webjars.npm</groupId>
			  <artifactId>bootstrap</artifactId>
			  <version>${webjars-bootstrap.version}</version>
			  <scope>runtime</scope>
			</dependency>""";

	private static final String LITERAL_BOOTSTRAP = BOOTSTRAP.replace("${webjars-bootstrap.version}", "5.3.8");

	private static final String EXTRA = """
			<dependency>
			  <groupId>com.example</groupId>
			  <artifactId>extra</artifactId>
			  <version>1.0</version>
			</dependency>""";

	private PomDependencies pom(String name, String bootVersion, String bootstrapVersion, String... dependencies)
			throws IOException {
		return pomWith(name, bootVersion, "<webjars-bootstrap.version>" + bootstrapVersion + "</webjars-bootstrap.version>", "",
				dependencies);
	}

	private PomDependencies pomWith(String name, String bootVersion, String properties, String extraSections,
			String... dependencies) throws IOException {
		String pom = """
				<project>
				  <parent>
				    <groupId>org.springframework.boot</groupId>
				    <artifactId>spring-boot-starter-parent</artifactId>
				    <version>%s</version>
				  </parent>
				  <properties>
				    %s
				  </properties>
				  %s
				  <dependencies>
				    %s
				  </dependencies>
				</project>
				""".formatted(bootVersion, properties, extraSections, String.join("\n", dependencies));
		return PomDependencies.read(Files.writeString(dir.resolve(name), pom));
	}

	@Test
	void identicalPomsDifferInNothing() throws IOException {
		PomDependencies upstream = pom("upstream.xml", "4.2.0", "5.3.9", CAFFEINE, BOOTSTRAP);
		PomDependencies wrapper = pom("wrapper.xml", "4.2.0", "5.3.9", CAFFEINE, BOOTSTRAP);

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of())).isEmpty();
	}

	@Test
	void aDifferentBootParentIsNamed() throws IOException {
		PomDependencies upstream = pom("upstream.xml", "4.2.0", "5.3.9");
		PomDependencies wrapper = pom("wrapper.xml", "4.1.2", "5.3.9");

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of())).contains(
				"parent: upstream org.springframework.boot:spring-boot-starter-parent:4.2.0, wrapper org.springframework.boot:spring-boot-starter-parent:4.1.2");
	}

	@Test
	void aDependencyMissingFromTheWrapperIsNamed() throws IOException {
		PomDependencies upstream = pom("upstream.xml", "4.2.0", "5.3.9", CAFFEINE);
		PomDependencies wrapper = pom("wrapper.xml", "4.2.0", "5.3.9");

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of()))
			.contains("missing from the wrapper: com.github.ben-manes.caffeine:caffeine (managed, runtime)");
	}

	@Test
	void aDependencyOnlyInTheWrapperIsNamedUnlessExempt() throws IOException {
		PomDependencies upstream = pom("upstream.xml", "4.2.0", "5.3.9");
		PomDependencies wrapper = pom("wrapper.xml", "4.2.0", "5.3.9", EXTRA);

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of()))
			.contains("only in the wrapper: com.example:extra (1.0, compile)");
		assertThat(wrapper.differencesFrom(upstream, Set.of("com.example:extra"), Set.of())).isEmpty();
	}

	@Test
	void versionsAreComparedAfterResolvingProperties() throws IOException {
		PomDependencies upstream = pom("upstream.xml", "4.2.0", "5.3.9", BOOTSTRAP);
		PomDependencies stale = pom("stale.xml", "4.2.0", "5.3.8", LITERAL_BOOTSTRAP);
		PomDependencies current = pom("current.xml", "4.2.0", "5.3.9",
				LITERAL_BOOTSTRAP.replace("5.3.8", "5.3.9"));

		assertThat(stale.differencesFrom(upstream, Set.of(), Set.of())).contains(
				"differs: org.webjars.npm:bootstrap upstream (5.3.9, runtime), wrapper (5.3.8, runtime)");
		assertThat(current.differencesFrom(upstream, Set.of(), Set.of())).isEmpty();
	}

	@Test
	void aDifferentScopeIsNamed() throws IOException {
		PomDependencies upstream = pom("upstream.xml", "4.2.0", "5.3.9", CAFFEINE);
		PomDependencies wrapper = pom("wrapper.xml", "4.2.0", "5.3.9",
				CAFFEINE.replace("<scope>runtime</scope>", "<scope>compile</scope>"));

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of())).contains(
				"differs: com.github.ben-manes.caffeine:caffeine upstream (managed, runtime), wrapper (managed, compile)");
	}

	@Test
	void aDifferentOptionalFlagIsNamed() throws IOException {
		String plain = CAFFEINE.replace("<scope>runtime</scope>", "<scope>compile</scope>");
		String optional = CAFFEINE.replace("<scope>runtime</scope>", "<optional>true</optional>");
		PomDependencies upstream = pom("upstream.xml", "4.2.0", "5.3.9", optional);
		PomDependencies wrapper = pom("wrapper.xml", "4.2.0", "5.3.9", plain);

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of())).contains(
				"differs: com.github.ben-manes.caffeine:caffeine upstream (managed, compile, optional), wrapper (managed, compile)");
	}

	@Test
	void testScopedDependenciesAreIgnored() throws IOException {
		String testScoped = CAFFEINE.replace("runtime", "test");
		PomDependencies withTestDependency = pom("with.xml", "4.2.0", "5.3.9", testScoped);
		PomDependencies without = pom("without.xml", "4.2.0", "5.3.9");

		assertThat(withTestDependency.differencesFrom(without, Set.of(), Set.of())).isEmpty();
		assertThat(without.differencesFrom(withTestDependency, Set.of(), Set.of())).isEmpty();
	}

	@Test
	void anUpstreamDependencyManagementSectionIsNamed() throws IOException {
		PomDependencies upstream = pomWith("upstream.xml", "4.2.0", "<a.version>1</a.version>",
				"<dependencyManagement><dependencies></dependencies></dependencyManagement>");
		PomDependencies wrapper = pomWith("wrapper.xml", "4.2.0", "<a.version>1</a.version>", "");

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of()))
			.contains("dependencyManagement: upstream declares one, mirror it in the wrapper");
	}

	@Test
	void aPropertyMissingFromTheWrapperIsNamed() throws IOException {
		PomDependencies upstream = pomWith("upstream.xml", "4.2.0", "<jackson-bom.version>2.21.0</jackson-bom.version>", "");
		PomDependencies wrapper = pomWith("wrapper.xml", "4.2.0", "", "");

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of()))
			.contains("property missing from the wrapper: jackson-bom.version (2.21.0)");
	}

	@Test
	void aDifferentPropertyValueIsNamed() throws IOException {
		PomDependencies upstream = pomWith("upstream.xml", "4.2.0", "<jackson-bom.version>2.21.0</jackson-bom.version>", "");
		PomDependencies wrapper = pomWith("wrapper.xml", "4.2.0", "<jackson-bom.version>2.20.0</jackson-bom.version>", "");

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of()))
			.contains("property differs: jackson-bom.version upstream 2.21.0, wrapper 2.20.0");
	}

	@Test
	void anIgnoredPropertyIsNotCompared() throws IOException {
		PomDependencies upstream = pomWith("upstream.xml", "4.2.0", "<checkstyle.version>12</checkstyle.version>", "");
		PomDependencies wrapper = pomWith("wrapper.xml", "4.2.0", "", "");

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of("checkstyle.version"))).isEmpty();
	}

	@Test
	void aWrapperOnlyPropertyIsNotADifference() throws IOException {
		PomDependencies upstream = pomWith("upstream.xml", "4.2.0", "", "");
		PomDependencies wrapper = pomWith("wrapper.xml", "4.2.0", "<petclinic.dir>x</petclinic.dir>", "");

		assertThat(wrapper.differencesFrom(upstream, Set.of(), Set.of())).isEmpty();
	}

	@Test
	void aDifferentClassifierOrTypeIsADifferentDependency() throws IOException {
		String plain = EXTRA;
		String classified = EXTRA.replace("</version>", "</version>\n<classifier>tests</classifier>");
		String typed = EXTRA.replace("</version>", "</version>\n<type>test-jar</type>");
		PomDependencies withPlain = pom("plain.xml", "4.2.0", "5.3.9", plain);
		PomDependencies withClassifier = pom("classified.xml", "4.2.0", "5.3.9", classified);
		PomDependencies withType = pom("typed.xml", "4.2.0", "5.3.9", typed);
		PomDependencies withBoth = pom("both.xml", "4.2.0", "5.3.9", plain, classified, typed);

		assertThat(withClassifier.differencesFrom(withPlain, Set.of(), Set.of())).containsExactly(
				"missing from the wrapper: com.example:extra (1.0, compile)",
				"only in the wrapper: com.example:extra:jar:tests (1.0, compile)");
		assertThat(withType.differencesFrom(withPlain, Set.of(), Set.of())).containsExactly(
				"missing from the wrapper: com.example:extra (1.0, compile)",
				"only in the wrapper: com.example:extra:test-jar (1.0, compile)");
		assertThat(withBoth.differencesFrom(withBoth, Set.of(), Set.of())).isEmpty();
		assertThat(withBoth.mainDependencies()).hasSize(3);
	}

	@Test
	void anUnresolvablePlaceholderIsNamed() {
		Path pom = dir.resolve("broken.xml");
		assertThatThrownBy(() -> {
			Files.writeString(pom, "<project><dependencies>" + BOOTSTRAP + "</dependencies></project>");
			PomDependencies.read(pom);
		}).isInstanceOf(IllegalStateException.class).hasMessageContaining("${webjars-bootstrap.version}");
	}

	@Test
	void aMissingPomNamesTheSubmoduleCommand() {
		Path missing = dir.resolve("nonexistent/pom.xml");

		assertThatThrownBy(() -> PomDependencies.read(missing)).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining(missing.toString())
			.hasMessageContaining("git submodule update --init");
	}

}
