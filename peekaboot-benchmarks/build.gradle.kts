plugins {
    id("peekaboot.java-conventions")
    id("me.champeau.jmh")
}

description = "Peekaboot Benchmarks - JMH micro-benchmarks and the overhead report tool, never published"

// The pom's property, so both builds run one JMH.
val pomJmhVersion = pomProperty("jmh.version")
val datasourceMicrometerVersion = pomProperty("datasource-micrometer.version")

dependencies {
    implementation(project(":peekaboot-backend"))
    implementation("org.openjdk.jmh:jmh-core:$pomJmhVersion")
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.springframework:spring-test")
    // A Boot web application brings these and peekaboot-backend marks them optional, so the hooks run against the real libraries.
    implementation("jakarta.servlet:jakarta.servlet-api")
    implementation("org.springframework:spring-webmvc")
    implementation("ch.qos.logback:logback-classic")
    implementation("io.opentelemetry:opentelemetry-sdk-trace")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    implementation("net.ttddyy.observation:datasource-micrometer:$datasourceMicrometerVersion")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
}

jmh {
    jmhVersion = pomJmhVersion
    // The plugin's default puts the tests on the benchmarks' classpath, the reverse of what Maven builds.
    includeTests = false
}

// Maven compiles src/jmh/java as a main source, so the tests see the benchmarks there too.
sourceSets.test {
    compileClasspath += sourceSets.jmh.get().output
    runtimeClasspath += sourceSets.jmh.get().output
}
