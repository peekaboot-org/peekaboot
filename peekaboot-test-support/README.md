# peekaboot-test-support

Shared test helpers for the sibling modules' test suites. It builds with the rest of the
reactor and is never published, so nothing an application depends on comes from here.

It holds six classes (`org.peekaboot.testsupport`):

- `LogCapture`, the logback `ListAppender` wrapper that `peekaboot-backend`,
  `peekaboot-spring-boot-autoconfigure` and `peekaboot-testing-app` tests use to assert on
  deliberate log events instead of letting them reach the console (see [`docs/TESTING.md`](../docs/TESTING.md)).
- `IntentionalLogFilter`, a logback appender filter for the console appender of
  `peekaboot-testing-app`'s `logback-test.xml`. It hides one deliberate line (logger name plus
  message regex) from the console while the root logger's Peekaboot appender still receives it.
- `Checkout`, which finds a directory of the checkout from a test's own classes. The tests of
  `peekaboot-spring-boot-autoconfigure` and `peekaboot-testing-app` that read a pom,
  `compose.yml` or another file of the build use it, so they do not depend on the working
  directory. `Checkout.ancestorHolding(anchor, entry)` walks up from where `anchor` was loaded
  to the nearest directory that holds `entry`. `.mvn` marks the reactor root.
- `ReducedClassPath`, a class loader over the test class path without the jars a test names. The
  tests of `peekaboot-backend` and `peekaboot-spring-boot-autoconfigure` that run without an
  optional library use it.
- `SettledHikariDataSource`, a Hikari pool for tests that evict a connection and close the pool
  right after. The plain pool can lock itself up for ten seconds there and then prints a WARN.
- `ResultSets`, whose `assertHasRow` moves to the next row and fails when there is none. Tests use
  it instead of `assertThat(rs.next()).isTrue()`, which PMD's `CheckResultSet` rejects
  ([pmd#5209](https://github.com/pmd/pmd/issues/5209)).

Its resources hold `sql-studio/*-plan.json`, SQL Studio's answers to an explain. The dashboard's
tests in `peekaboot-testing-app` show them, and `DashboardPlansTest` in `peekaboot-backend` reads
the database's text in each again, so an answer that is out of date fails there.

## Why it is a module of its own

`LogCapture` used to live in `peekaboot-backend`'s test tree and reach the other modules as
an attached `-tests` jar (Maven) or test fixtures (Gradle). That collides with publishing
to Maven Central:

- `central-publishing-maven-plugin`'s `excludeArtifacts` matches artifactId only
  (bytecode-verified), so a `-tests` classifier of a published artifactId cannot be kept
  out of the Central bundle.
- Unbinding the test-jar execution under the release profile breaks the release reactor
  instead. The consuming module's `<type>test-jar</type>` dependency then fails to resolve
  under `deploy -DskipTests`.

A separate, never-published module has neither problem. The whole artifact stays out of the
bundle via `skipPublishing`, the per-module switch of `central-publishing-maven-plugin`
that `peekaboot-coverage` also uses, and the sibling modules consume it as a plain
test-scope dependency that always resolves in the reactor.

## Rules

- **Test scope only.** Sibling modules may depend on this module exclusively with
  `<scope>test</scope>` / `testImplementation`; it must never leak into a published compile
  or runtime classpath.
- **Never published.** No release step uploads this jar. Keep `skipPublishing` set.
- **No dependency on the sibling modules.** Only logback, slf4j and AssertJ, and
  Hikari as an optional one. The backend's own
  fixture builders (`Spans`, `SpanNodes`, `TraceTrees`, `RequestCompletedEvents`, `TraceStores`)
  construct backend domain types and therefore stay in `peekaboot-backend`'s test tree.
  Moving them here would create a dependency cycle.
