plugins {
    id("peekaboot.java-conventions")
    id("org.springframework.boot")
    id("com.gorylenko.gradle-git-properties")
}

description = "Peekaboot Testing App - sample application for manual and automated UI testing"

// In Maven this module deliberately parents to spring-boot-starter-parent, which proves
// it builds on Boot's plugin defaults and on nothing in peekaboot-parent (BUILD.md, "The
// reactor"). Gradle has no counterpart to a Maven parent, so this module shares the
// conventions.

val springBootVersion = pomProperty("spring-boot.version")

dependencies {
    // Settles transitives at the Boot BOM's versions, as a BOM import does for a Maven host.
    implementation(enforcedPlatform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:${pomProperty("springdoc.version")}")
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-aspectj")
    implementation("com.github.gavlyukovskiy:datasource-proxy-spring-boot-starter:2.1.0")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.boot:spring-boot-starter-liquibase")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    // the order confirmation mail; the app declares its own sender, in lockstep with pom.xml
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation(project(":peekaboot-spring-boot-starter"))

    // developmentOnly comes from the Boot plugin, so the convention plugin's BOM import
    // does not reach it
    developmentOnly(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    developmentOnly("org.springframework.boot:spring-boot-docker-compose")
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("com.mysql:mysql-connector-j")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-resttestclient")
    // test scope only, exactly like the Maven build: proves the SecurityFilterChain the
    // website's security page tells readers to write, without securing the sample app.
    testImplementation("org.springframework.boot:spring-boot-starter-security")
    testImplementation("com.h2database:h2")
    testImplementation("io.micrometer:micrometer-observation-test")
    // real engines for the ITs whose subject is that engine or the demo profile, in lockstep with pom.xml
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-mysql")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-kafka")
    // shared test support (LogCapture, IntentionalLogFilter)
    testImplementation(project(":peekaboot-test-support"))
    testImplementation("com.microsoft.playwright:playwright:${pomProperty("playwright.version")}")
    // the axe-core rule engine, in lockstep with pom.xml
    testImplementation("com.deque.html.axe-core:playwright:4.14.1")
    // the OpenAPI document's validator, in lockstep with pom.xml
    testImplementation("com.networknt:json-schema-validator:${pomProperty("json-schema-validator.version")}")
}

// The pom's liquibase.version override (why: see there); forced, as the enforced Boot platform outranks a constraint.
configurations.configureEach {
    resolutionStrategy.force("org.liquibase:liquibase-core:${pomProperty("liquibase.version")}")
}

// The boot-line CI job runs the app on a newer Boot line than the one the starter is built on.
providers.gradleProperty("peekaboot.boot.version").orNull?.let { bootVersion ->
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.springframework.boot" && requested.name == "spring-boot-dependencies") {
                useVersion(bootVersion)
            }
        }
    }
}

// The Maven module's annotationProcessorPaths lists Error Prone alone, so its jar carries no
// configuration metadata.
configurations.annotationProcessor {
    exclude(group = "org.springframework.boot", module = "spring-boot-configuration-processor")
}

// Maven compiles this module with -parameters (spring-boot-starter-parent default).
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-parameters")
}

val outputTimestamp = pomProperty("project.build.outputTimestamp")

springBoot {
    // Fixed build.time (the same instant Maven stamps), so the boot jar is byte-identical
    // across rebuilds and across the two build systems.
    buildInfo {
        properties {
            time = outputTimestamp
        }
    }
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootBuildImage>("bootBuildImage") {
    imageName = "ghcr.io/peekaboot-org/peekaboot-testing-app:${project.version}"
    builder = pomProperty("container-image.builder")
    buildpacks = listOf("docker.io/paketobuildpacks/java", "docker.io/paketobuildpacks/health-checker")
    environment = mapOf(
        "BP_OCI_SOURCE" to "https://github.com/peekaboot-org/peekaboot",
        "BP_HEALTH_CHECKER_ENABLED" to "true",
        // The memory calculator's ~25k class estimate starves Metaspace; the warm app loads ~30k.
        "BPE_DEFAULT_BPL_JVM_LOADED_CLASS_COUNT" to "40000",
    )
    dependsOn(tasks.named("generateGitProperties"))
    environment.put("BP_OCI_REVISION", provider { gitProps().getValue("git.commit.id") })
}

@Suppress("UNCHECKED_CAST")
fun gitProps() = project.extra["gitProps"] as Map<String, String>

// gorylenko writes git.properties into a generated resources dir that the sources jar
// sweeps up; the ordering edge has to be explicit (this module is not published, so the
// extra file in its sources jar is harmless).
tasks.named("sourcesJar") {
    dependsOn(tasks.named("generateGitProperties"))
}

gitProperties {
    failOnNoGitDirectory = false
    // Read by bootBuildImage's revision label once generateGitProperties has run.
    extProperty = "gitProps"
    // Pinned like build.time above: git-commit-id on the Maven side derives
    // git.build.time from project.build.outputTimestamp for reproducible builds.
    customProperty("git.build.time", outputTimestamp)
    keys = listOf(
        "git.branch",
        "git.tags",
        "git.build.time",
        "git.build.version",
        "git.commit.id.abbrev",
        "git.commit.id",
        "git.commit.time",
    )
}

// The *IT classes that run in a JVM of their own; the testing-app pom's peekaboot.it.otel-conventions says why.
val otelConventionsTag = pomProperty("peekaboot.it.otel-conventions")

val otelConventionsIntegrationTest = registerIntegrationTest(
    "otelConventionsIntegrationTest",
    "Runs the *IT classes that need a JVM of their own (OpenTelemetry conventions).",
) {
    include("**/*IT.class")
    useJUnitPlatform { includeTags(otelConventionsTag) }
    shouldRunAfter(tasks.named("integrationTest"))
}

// The failsafe plain-jdbc execution: the pom's *.java include patterns, without the OpenTelemetry JDBC module.
val plainJdbcIntegrationTest = registerIntegrationTest(
    "plainJdbcIntegrationTest",
    "Reruns the SQL and trace *IT classes without the OpenTelemetry JDBC module.",
) {
    classpath = classpath.filter { !it.name.startsWith("datasource-micrometer-opentelemetry") }
    include(pomProperty("peekaboot.it.plain-jdbc").split(",").map { it.trim().removeSuffix(".java") + ".class" })
    systemProperty("peekaboot.it.jdbc-mode", "plain")
    shouldRunAfter(tasks.named("integrationTest"))
}

listOf(tasks.named<Test>("integrationTest"), plainJdbcIntegrationTest).forEach {
    it.configure {
        useJUnitPlatform { excludeTags(otelConventionsTag) }
    }
}

// The *IT suite runs concurrent test classes in one JVM; same knobs as the Maven build, with
// the pom's defaults (-Ppeekaboot.it.threads=1 serializes for debugging).
listOf(tasks.named<Test>("integrationTest"), otelConventionsIntegrationTest, plainJdbcIntegrationTest).forEach {
    it.configure {
        maxHeapSize = pomProperty("peekaboot.it.max-heap")
        val threads = providers.gradleProperty("peekaboot.it.threads").getOrElse(pomProperty("peekaboot.it.threads"))
        val browser = providers.gradleProperty("peekaboot.it.browser").getOrElse(pomProperty("peekaboot.it.browser"))
        systemProperty("peekaboot.it.browser", browser)
        // Same split as the Maven per-engine profiles: only Chromium runs the tests whose
        // subject is Chromium's own behaviour.
        if (browser != "chromium") {
            useJUnitPlatform { excludeTags("chromium-only") }
        }
        systemProperty("junit.jupiter.execution.parallel.enabled", "true")
        systemProperty("junit.jupiter.execution.parallel.mode.default", "same_thread")
        systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "concurrent")
        systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
        systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", threads)
        systemProperty("junit.jupiter.execution.parallel.config.fixed.max-pool-size", threads)
    }
}

// TestImages reads the images the tests start from compose.yml. Declared as an input, or a bump
// there alone would leave both test tasks up to date.
tasks.withType<Test>().configureEach {
    inputs.file("compose.yml").withPropertyName("composeFile").withPathSensitivity(PathSensitivity.RELATIVE)
}

// PetClinicPlaywrightVersionTest compares the Playwright versions of both poms. Declared as inputs,
// or a bump in either pom alone would leave the guard up to date.
tasks.withType<Test>().configureEach {
    inputs.file("pom.xml").withPropertyName("testingAppPom").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("../peekaboot-petclinic/pom.xml").withPropertyName("petClinicPom").withPathSensitivity(PathSensitivity.RELATIVE)
}
