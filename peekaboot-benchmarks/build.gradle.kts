plugins {
    id("peekaboot.java-conventions")
    id("me.champeau.jmh")
}

description = "Peekaboot Benchmarks - JMH micro-benchmarks and the overhead report tool, never published"

// The pom's property, so both builds run one JMH.
val pomJmhVersion = pomProperty("jmh.version")

dependencies {
    implementation(project(":peekaboot-backend"))
    implementation("org.openjdk.jmh:jmh-core:$pomJmhVersion")
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.springframework:spring-test")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
}

jmh {
    jmhVersion = pomJmhVersion
}
