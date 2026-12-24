plugins {
    id("peekaboot.java-conventions")
}

description = "Peekaboot Backend - Spring Boot controllers, services, and lifecycle listeners"

val datasourceMicrometerVersion = pomProperty("datasource-micrometer.version")

dependencies {
    api("org.springframework.boot:spring-boot")
    api("tools.jackson.core:jackson-databind")
    api("io.micrometer:micrometer-core")
    api("io.micrometer:micrometer-tracing")
    api("net.osslabz:jdbc-url-parser:0.2.1")
    api("com.cronutils:cron-utils:9.2.1")

    // Maven <optional> deps: the host app's own starters provide these at runtime,
    // auto-configuration conditions guard their use.
    compileOnly("org.springframework.boot:spring-boot-web-server")
    compileOnly("org.springframework:spring-webmvc")
    // ErrorAttributes for the error page, see PeekabootErrorView
    compileOnly("org.springframework.boot:spring-boot-webmvc")
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    compileOnly("ch.qos.logback:logback-classic")
    compileOnly("com.zaxxer:HikariCP")
    // StudioConnections looks behind Spring's connection proxies where the host application has them
    compileOnly("org.springframework:spring-jdbc")
    compileOnly("org.hibernate.orm:hibernate-core")
    // SpringSecurityCsrfTokenReader, which the auto-configuration creates only where the host brings Spring Security
    compileOnly("org.springframework.security:spring-security-web")
    compileOnly("io.opentelemetry:opentelemetry-sdk-trace")
    // QueryParameterObservationFilter reads datasource-micrometer's QueryContext; the starter
    // brings the library, and the filter's auto-configuration stays away without it
    compileOnly("net.ttddyy.observation:datasource-micrometer:$datasourceMicrometerVersion")

    // The toolbar shell inlines stylesheets that ship in peekaboot-frontend, read off
    // the runtime classpath. Test scope only: a compile-scope edge would invert the
    // layering, in which frontend is a passive resource bundle nothing depends on.
    testImplementation(project(":peekaboot-frontend"))
    // shared test support (LogCapture)
    testImplementation(project(":peekaboot-test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // otherwise resolves only transitively through spring-boot-starter-test, so a
    // starter change could remove it silently
    testImplementation("org.awaitility:awaitility")
    testImplementation("org.springframework.boot:spring-boot-starter-web")
    testImplementation("org.springframework.boot:spring-boot-starter-actuator")
    testImplementation("io.micrometer:micrometer-observation-test")
    // the SDK's own SpanData fixture for the exporter tests; versioned by the BOM
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
    testImplementation("org.springframework.security:spring-security-web")
    testImplementation("com.h2database:h2")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa")
    testImplementation("org.springframework.boot:spring-boot-starter-thymeleaf")
}

// The configuration processor turns the @ConfigurationProperties Javadoc into the metadata
// an IDE offers on peekaboot.* keys. Nothing else notices when it stops running.
// Mirrors the Maven enforcer rule on this module.
val checkConfigurationMetadata = tasks.register("checkConfigurationMetadata") {
    description = "Fails if spring-boot-configuration-processor produced no metadata."
    group = "verification"
    dependsOn(tasks.compileJava)
    val metadata = tasks.compileJava.map {
        it.destinationDirectory.file("META-INF/spring-configuration-metadata.json").get().asFile
    }
    doLast {
        check(metadata.get().isFile) { "The configuration processor produced no metadata at ${metadata.get()}." }
    }
}

tasks.named("check") { dependsOn(checkConfigurationMetadata) }
