# peekaboot-petclinic

Upstream Spring PetClinic, unchanged, with the Peekaboot starter added. It is the app behind petclinic.peekaboot.org.

The module is not part of Peekaboot's reactor. Its pom compiles the sources and resources of the `spring-petclinic/` submodule as extra source roots, under a Spring Boot parent at upstream's version.

## Building

```bash
git submodule update --init
./mvnw --batch-mode -f peekaboot-petclinic/pom.xml verify
```

Without the submodule, the build stops at `require-petclinic-submodule` and says so.

## Keeping up with upstream

`UpstreamPomSyncTest` compares this pom with `spring-petclinic/pom.xml`. It fails when the Boot parent version differs, or when a dependency outside test scope differs in version, scope or `optional`. Versions are compared after resolving properties. It also fails when upstream declares a `dependencyManagement` section, and when an upstream property is missing or different here. Properties of upstream's own build tooling are listed in `IGNORED_PROPERTIES`, as is `java.version`, which differs on purpose. Dependencies the wrapper adds on purpose are listed in `WRAPPER_ONLY`.

After bumping the submodule pin, run the build. Each line of the failure names one difference:

- `parent: ...` means upstream moved to another Boot version. Set the parent version to match.
- `missing from the wrapper: ...` means upstream added a dependency. Copy it.
- `only in the wrapper: ...` means upstream dropped one. Remove it, or add it to `WRAPPER_ONLY` if it should stay.
- `property missing from the wrapper: ...` and `property differs: ...` mean upstream added or changed a property. Copy it, or add it to `IGNORED_PROPERTIES` if the wrapper doesn't need it.
- `dependencyManagement: ...` means upstream now manages versions itself. Mirror the section.
- `differs: ...` means a version, scope or `optional` changed. Copy upstream's value, including the `webjars-*` version properties.
