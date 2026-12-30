plugins {
    id("peekaboot.java-conventions")
}

description = "Peekaboot Auto-configuration - Spring Boot auto-configuration"

val datasourceMicrometerVersion = pomProperty("datasource-micrometer.version")
val springdocVersion = pomProperty("springdoc.version")

dependencies {
    api(project(":peekaboot-backend"))
    api(project(":peekaboot-frontend"))
    api("org.springframework.boot:spring-boot-autoconfigure")
    // EndpointExposureOutcomeContributor + EndpointExposure for the exposure contributor
    api("org.springframework.boot:spring-boot-actuator-autoconfigure")
    api("jakarta.annotation:jakarta.annotation-api")

    // OtelSpanExporter implements the SDK's SpanExporter, and backend keeps the SDK
    // compile-only, so without it SpotBugs cannot resolve that supertype
    compileOnly("io.opentelemetry:opentelemetry-sdk-trace")
    // compile-only reference for @ConditionalOnClass(HealthEndpoint)
    compileOnly("org.springframework.boot:spring-boot-health")
    compileOnly("org.springframework.boot:spring-boot-flyway")
    compileOnly("org.flywaydb:flyway-core")
    compileOnly("org.springframework.boot:spring-boot-liquibase")
    compileOnly("org.liquibase:liquibase-core")
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    // ErrorMvcAutoConfiguration and ErrorAttributes for the error page
    compileOnly("org.springframework.boot:spring-boot-webmvc")
    // the Tomcat context customizer that keeps forwards working, see TomcatForwardResponseCustomizer
    compileOnly("org.springframework.boot:spring-boot-tomcat")
    compileOnly("org.apache.tomcat.embed:tomcat-embed-core")
    compileOnly("ch.qos.logback:logback-classic")
    compileOnly("org.springframework:spring-webmvc")
    compileOnly("io.micrometer:micrometer-observation")
    compileOnly("org.springframework.boot:spring-boot-micrometer-observation")
    // SpringDocUtils, to keep Peekaboot's controllers out of the host's OpenAPI document
    compileOnly("org.springdoc:springdoc-openapi-starter-common:$springdocVersion")
    // the connection factories for the Redis target in the health report; javac needs both
    // client libraries to read their factories
    compileOnly("org.springframework.data:spring-data-redis")
    compileOnly("io.lettuce:lettuce-core")
    // org.json clashes with the android-json that spring-boot-starter-test brings
    compileOnly("redis.clients:jedis") { exclude(group = "org.json", module = "json") }
    // JavaMailSenderImpl for the mail target in the health report
    compileOnly("org.springframework.boot:spring-boot-mail")
    // the Kafka and MongoDB connection details the systems readers declare; never brought into an
    // application that has neither
    compileOnly("org.springframework.boot:spring-boot-kafka")
    compileOnly("org.springframework.boot:spring-boot-mongodb")
    compileOnly("org.mongodb:mongodb-driver-core")
    // the Hibernate meters the insights panels read, bound from a session factory's statistics;
    // never brought into an application that has no Hibernate
    compileOnly("org.hibernate.orm:hibernate-core")

    // SystemsAutoConfigurationTest declares real Kafka and MongoDB connection details
    testImplementation("org.springframework.boot:spring-boot-kafka")
    testImplementation("org.springframework.boot:spring-boot-mongodb")
    testImplementation("org.mongodb:mongodb-driver-core")
    // RedisHealthConnectionsTest builds real Lettuce and Jedis factories without starting them
    testImplementation("org.springframework.data:spring-data-redis")
    testImplementation("io.lettuce:lettuce-core")
    testImplementation("redis.clients:jedis") { exclude(group = "org.json", module = "json") }
    // shared test support (LogCapture)
    testImplementation(project(":peekaboot-test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-actuator")
    testImplementation("org.springframework.boot:spring-boot-starter-web")
    testImplementation("org.springframework.boot:spring-boot-resttestclient")
    // OpenTelemetry tracing for auto-configuration integration tests
    testImplementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    // DataSourceAutoConfiguration + an in-memory H2: the lifecycle tests prove the
    // database metadata path against an auto-configured DataSource
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
    testImplementation("com.h2database:h2")
    testImplementation("org.springdoc:springdoc-openapi-starter-common:$springdocVersion")
    // QueryParameterAutoConfigurationTest proves the class condition with and without QueryContext
    testImplementation("net.ttddyy.observation:datasource-micrometer:$datasourceMicrometerVersion")
}

// TestSourceConventionsTest scans every module's test sources. Declared as inputs, or a change
// to one in another module would leave this task up to date and the scan not run.
tasks.test {
    val reactorTestSources = rootProject.subprojects.map {
        fileTree(it.projectDir.resolve("src/test/java")) { include("**/*.java") }
    }
    inputs.files(reactorTestSources)
        .withPropertyName("reactorTestSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// BuildVersionLockstepTest, RuntimeDependencyAllowListTest and
// StarterOptionalDependencyContractTest hold the poms, the Gradle scripts, gradle.properties and
// cliff.toml to each other. Declared as inputs, or an edit to one that changes no classpath
// would leave this task up to date and the three not run.
tasks.test {
    val reactorBuildFiles = rootProject.fileTree(rootDir) {
        include("pom.xml", "*/pom.xml", "*.gradle.kts", "*/*.gradle.kts", "buildSrc/src/**/*.gradle.kts")
        include("gradle.properties", ".github/release-notes/cliff.toml")
    }
    inputs.files(reactorBuildFiles)
        .withPropertyName("reactorBuildFiles")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
