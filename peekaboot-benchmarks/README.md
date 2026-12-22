# peekaboot-benchmarks

Benchmarks that measure what Peekaboot costs a host application. The module builds with the
rest of the reactor in Maven and Gradle and is never published.

It holds two things:

- JMH micro-benchmarks in `src/jmh/java` (`org.peekaboot.benchmarks.jmh`).
- The overhead report tool in `src/main/java` (`org.peekaboot.benchmarks.report`).

The container-based overhead benchmark itself sits in `overhead/`. Its `app/pom.xml` is not a
module and stays out of both builds.

Methodology and results are written up here once the first session is done.

## Build

```bash
./mvnw -pl peekaboot-benchmarks -am verify          # writes target/peekaboot-benchmarks.jar
./gradlew :peekaboot-benchmarks:build :peekaboot-benchmarks:jmhJar
```

Both builds read the JMH version from `jmh.version` in this module's `pom.xml`.

## Run

```bash
java -jar peekaboot-benchmarks/target/peekaboot-benchmarks.jar        # Maven jar
java -jar peekaboot-benchmarks/build/libs/peekaboot-benchmarks-*-jmh.jar   # Gradle jar
```

JMH never runs in CI. Run it on an idle machine.
