plugins {
    id("peekaboot.java-conventions")
}

description = "Peekaboot Test Support - shared test helpers for the sibling modules' tests, never published"

dependencies {
    // api, not implementation: LogCapture's API is logback's (Level, ListAppender)
    api("org.slf4j:slf4j-api")
    api("ch.qos.logback:logback-classic")
    // api: assertRefreshCancelled is an assertion of the consuming tests' own AssertJ
    api("org.assertj:assertj-core")
    // compileOnly: a sibling that tests without Hikari does not get it from here
    compileOnly("com.zaxxer:HikariCP")

    testImplementation("com.zaxxer:HikariCP")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
