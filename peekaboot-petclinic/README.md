# peekaboot-petclinic

Upstream Spring PetClinic, unchanged, with the Peekaboot starter added. It is the app behind petclinic.peekaboot.org.

The module is not part of Peekaboot's reactor. Its pom compiles the sources and resources of the `spring-petclinic/` submodule as extra source roots, under a Spring Boot parent at upstream's version.

## Building

```bash
git submodule update --init
./mvnw --batch-mode -f peekaboot-petclinic/pom.xml verify
```

Without the submodule, the build stops at `require-petclinic-submodule` and says so.

## Running locally

Docker must be running. Boot's Docker Compose support starts the PostgreSQL service from `compose.yml` and wires the datasource, so no database setup is needed.

```bash
./mvnw --batch-mode -f peekaboot-petclinic/pom.xml spring-boot:run -Dspring-boot.run.profiles=postgres
```

The app listens on port 8085. The Peekaboot dashboard is at `http://localhost:8085/peekaboot/`. Stop the run, then `docker compose -f peekaboot-petclinic/compose.yml down` removes the container.

## Demo profile (`application-demo.yml`)

The `demo` profile runs PetClinic as the anonymous public demo on a container host, with PostgreSQL as a sidecar and a proxy in front. Activate it with `postgres`, so upstream's profile comes first and `demo` wins on shared keys. Peekaboot's guard and unmasking are off, host details are hidden (`peekaboot.insights.host-details.enabled`), storage is off, and the trace store keeps 200 traces. Tomcat applies the proxy's `X-Forwarded-*` headers, and sessions live in a cookie only, so no session id reaches a URL or a trace. The application is named `petclinic`. Peekaboot's error page replaces PetClinic's `error.html` (`peekaboot.error-page.override`). Docker Compose is off. Actuator exposes `health` and `metrics` only, and readiness covers the database. The probes are left to the host, which sets them as environment variables. PetClinic's data resets to upstream's seed every hour (`petclinic.demo.reset-cron`), and the traces Peekaboot recorded are forgotten with it (needs Peekaboot 1.7.0, which adds `RecordedTraces`).

The build generates `META-INF/build-info.properties` and a `git.properties`, so the Overview shows build and git info. The git info describes the PetClinic submodule's commit, not this repository's, because PetClinic is the app on show. The submodule is checked out detached, so the plugin reports the commit id as the branch.

| Expects | What |
| --- | --- |
| `DEMO_POSTGRES_ADDRESS` | The sidecar's `host:port`. It serves database `petclinic` to user `petclinic`. |
| `/run/secrets/spring.datasource.password` | The database password. Without it the password is empty and the connection fails. |
| `SPRING_PROFILES_ACTIVE=postgres,demo` | The profile pair. |

`compose.yml` starts the same PostgreSQL image for local runs, and `PetClinicDemoIT` reads its image from there.

## Image

```bash
./mvnw --batch-mode -f peekaboot-petclinic/pom.xml -Pcontainer-image package -DskipTests
```

This builds `ghcr.io/peekaboot-org/peekaboot-petclinic:<Peekaboot version>-<upstream commit>`, for example `1.7.0-3be767b`, with Paketo buildpacks. Docker must be running. The tag names both parts that make up the app, so it says what runs. The app listens on 8085, and the image carries a health checker that probes `THC_PATH`.

The labels `org.opencontainers.image.version` (the tag), `org.opencontainers.image.revision` (this repository's commit) and `org.opencontainers.image.source` identify the build.

## Validating a Peekaboot snapshot

The starter version is the `peekaboot.version` property, `1.7.0` by default. To build against unreleased work:

```bash
./mvnw --batch-mode -U -f peekaboot-petclinic/pom.xml verify -Dpeekaboot.version=<x.y.z-SNAPSHOT or x.y.z-<branch>-SNAPSHOT>
```

## Walk

`PetClinicWalkIT` drives the demo's pages in a browser. For each page it checks the page's state (status, toolbar present, no error page, no unexpected browser errors) and Peekaboot's verdict on the page's trace. The walk pins fixes that are not released yet, so it runs only with `-Pwalk`, against a snapshot. The image build leaves it out.

```bash
./mvnw --batch-mode -U -f peekaboot-petclinic/pom.xml verify -Pwalk -Dpeekaboot.version=<x.y.z-SNAPSHOT> -Dit.test=PetClinicWalkIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

`DemoDataResetWalkIT` checks that the demo-data reset's TRUNCATE keeps its SQL text in the job's trace, and is also walk-tagged. Without `-Dit.test`, `-Pwalk` runs every IT in the module, both walk classes included, which is what the `validate` job does.

It needs Docker and a Playwright browser. Add `-Dpeekaboot.it.browser=firefox` or `webkit` for another engine (`chromium` by default).

In CI the `validate` job walks it in Chromium against the snapshot it validates, and on a pull request a second time against dev's snapshot. Every release walks it in Chromium, Firefox and WebKit, and the nightly in `petclinic.yml` does when PetClinic's paths changed since the last nightly that ran its tests.

## Keeping up with upstream

`UpstreamPomSyncTest` compares this pom with `spring-petclinic/pom.xml`. It fails when the Boot parent version differs, or when a dependency outside test scope differs in version, scope or `optional`. Versions are compared after resolving properties. It also fails when upstream declares a `dependencyManagement` section, and when an upstream property is missing or different here. Properties of upstream's own build tooling are listed in `IGNORED_PROPERTIES`, as is `java.version`, which differs on purpose. Dependencies the wrapper adds on purpose are listed in `WRAPPER_ONLY`.

After bumping the submodule pin, run the build. Each line of the failure names one difference:

- `parent: ...` means upstream moved to another Boot version. Set the parent version to match.
- `missing from the wrapper: ...` means upstream added a dependency. Copy it.
- `only in the wrapper: ...` means upstream dropped one. Remove it, or add it to `WRAPPER_ONLY` if it should stay.
- `property missing from the wrapper: ...` and `property differs: ...` mean upstream added or changed a property. Copy it, or add it to `IGNORED_PROPERTIES` if the wrapper doesn't need it.
- `dependencyManagement: ...` means upstream now manages versions itself. Mirror the section.
- `differs: ...` means a version, scope or `optional` changed. Copy upstream's value, including the `webjars-*` version properties.

## How a release and an upstream bump reach the demo

1. Dependabot opens a pull request for a Peekaboot release (`peekaboot.version`) or for a new upstream pin. The `validate` job checks it and walks it against dev's snapshot.
2. Merge it into `dev`. The `image` job pushes `ghcr.io/peekaboot-org/peekaboot-petclinic:<peekaboot.version>-<upstream commit>`. When the merge was automatic it starts no push run, so dispatch it: `gh workflow run petclinic.yml --ref dev -f job=image`.
3. Bump the tag in compose-h1r2 `containerized-services/petclinic/compose.yml` and in the README row.
4. Deploy, with Xar's go.
