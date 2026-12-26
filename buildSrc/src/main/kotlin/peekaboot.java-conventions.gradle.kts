import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

/*
 * The Gradle counterpart of peekaboot-parent: compiler setup (the pom's release level, Error
 * Prone, configuration-processor-friendly), the four static-analysis gates at `check`, JaCoCo,
 * reproducible archives, and the unit/IT lifecycle split (`test` runs *Test and *Tests,
 * `integrationTest` runs *IT and hangs off `check`). Maven is the system of record: tool
 * versions it declares as pom properties are read from there, the rest and the config file
 * locations must stay in lockstep with it.
 */
plugins {
    `java-library`
    jacoco
    checkstyle
    pmd
    id("com.github.spotbugs")
    id("com.diffplug.spotless")
    id("net.ltgt.errorprone")
}

group = "org.peekaboot"
// version comes from the poms via settings.gradle.kts, and so does every other value the
// poms declare as a property.
val springBootVersion = pomProperty("spring-boot.version")

java {
    withSourcesJar()
    withJavadocJar()
}

// Same doclint as the Maven javadoc plugin: every check except "missing" is an error.
tasks.withType<Javadoc>().configureEach {
    (options as StandardJavadocDocletOptions).addBooleanOption("Xdoclint:all,-missing", true)
}

// Reproducible archives: stable entry order, no timestamps - the Gradle counterpart
// of Maven's project.build.outputTimestamp.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Mirrors the pom's licence-files execution, which puts both files under META-INF/ of the main jar.
tasks.named<Jar>("jar") {
    metaInf {
        from(rootProject.files("LICENSE", "NOTICE"))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = pomProperty("peekaboot.java.version").toInt()
    options.encoding = "UTF-8"
    // Error Prone reports its findings as warnings; this is what makes it a gate.
    options.compilerArgs.add("-Werror")
}

// An incremental compile hands the aggregating configuration processor class files, and
// metadata read from those has no descriptions or defaults.
tasks.named<JavaCompile>("compileJava") {
    options.isIncremental = false
}

// Maven <optional>true</optional> deps are visible to the module's own tests; Gradle's
// compileOnly is not. This restores that visibility without making anything transitive.
configurations.testImplementation.get().extendsFrom(configurations.compileOnly.get())

// Resolves the plain mockito-core jar so Test JVMs can register it as a Java agent,
// avoiding the inline-mock-maker's self-attach warning (mirrors the Maven argLine).
// Its version comes from the Spring Boot BOM, so the configuration has to resolve
// transitively - a non-transitive one ignores the platform's constraints - and the
// artifact view then keeps only the mockito-core jar out of the resolved graph.
val mockitoAgent = configurations.create("mockitoAgent")
val mockitoAgentJar = mockitoAgent.incoming.artifactView {
    componentFilter { it is ModuleComponentIdentifier && it.module == "mockito-core" }
}.files

dependencies {
    // The Spring Boot BOM on every module, like peekaboot-parent's dependencyManagement
    // import: modules name managed artifacts without a version.
    api(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    annotationProcessor(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    "mockitoAgent"(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    errorprone("com.google.errorprone:error_prone_core:${pomProperty("errorprone.version")}")
    // Reactor-wide like the Maven parent's annotationProcessorPaths, so a
    // @ConfigurationProperties class in any module ships its metadata from both builds.
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
    "mockitoAgent"("org.mockito:mockito-core")
    // Gradle 9 no longer puts the launcher on the test runtime classpath itself.
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Boot prints its banner to stdout, past the console appender's WARN threshold.
    systemProperty("spring.main.banner-mode", "off")
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-javaagent:${mockitoAgentJar.singleFile}")
    })
    // jsqlparser's generated token manager has a method too large to instrument
    // (MethodTooLargeException at every testing-app JVM start); third-party, not measured.
    // Same exclusion as the Maven agents' prepare-agent configuration.
    extensions.configure(JacocoTaskExtension::class) {
        excludes = listOf("net.sf.jsqlparser.*")
    }
}

// Lifecycle split, same naming convention as surefire/failsafe: *Test and *Tests at `test`,
// *IT (everything that boots a real application) at `integrationTest`.
tasks.test {
    // Surefire's include semantics, not a bare *IT exclusion: a class matching neither
    // pattern (e.g. ScreenshotCapture, which needs Docker) runs under NO lifecycle task,
    // exactly like in the Maven build.
    include("**/*Test.class", "**/*Tests.class")
}

registerIntegrationTest("integrationTest", "Runs the *IT classes (tests that boot a real application).") {
    include("**/*IT.class")
    shouldRunAfter(tasks.test)
}

jacoco {
    toolVersion = pomProperty("jacoco.version")
}

checkstyle {
    toolVersion = pomProperty("checkstyle.version")
    configFile = rootProject.file("config/checkstyle.xml")
}

pmd {
    toolVersion = pomProperty("pmd.version")
    ruleSets = listOf() // the built-in default ruleset must not leak in beside ours
    ruleSetFiles = files(rootProject.file("config/pmd-ruleset.xml"), rootProject.file("config/pmd-ruleset-main-only.xml"))
}

spotbugs {
    toolVersion = "4.10.5"
    excludeFilter = rootProject.file("config/spotbugs-exclude.xml")
}

// The plugin has no second exclude-filter property, so the test filter goes in as an extra -exclude.
// extraArgs fingerprints only the path, so the file is declared as an input to rerun on an edit.
tasks.named<com.github.spotbugs.snom.SpotBugsTask>("spotbugsTest") {
    val testExcludeFilter = rootProject.file("config/spotbugs-exclude-test.xml")
    extraArgs.addAll("-exclude", testExcludeFilter.absolutePath)
    inputs.file(testExcludeFilter)
        .withPathSensitivity(PathSensitivity.RELATIVE)
        .withPropertyName("testExcludeFilter")
}

spotless {
    java {
        palantirJavaFormat("2.97.0")
    }
}

// Mirrors the Maven spotless-apply-local profile: local builds auto-format before
// compiling, CI (CI=true) only checks so unformatted commits still fail there.
if (System.getenv("CI") == null) {
    tasks.withType<JavaCompile>().configureEach {
        dependsOn(tasks.named("spotlessApply"))
    }
}
