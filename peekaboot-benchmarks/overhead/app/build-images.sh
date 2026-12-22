#!/usr/bin/env bash
# Usage: build-images.sh <docker|podman> <peekaboot.version>
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "usage: $0 <docker|podman> <peekaboot.version>" >&2
  exit 2
fi
cli=$1
peekaboot_version=$2

here=$(cd "$(dirname "$0")" && pwd)
mvnw="$here/../../../mvnw"

# The profile is also the image tag, except that the baseline has no profile.
build() {
  tag=$1
  shift
  "$mvnw" -f "$here/pom.xml" clean package -DskipTests -Dpeekaboot.version="$peekaboot_version" "$@"
  # The context is a scratch copy so each image holds only its own jar.
  context=$(mktemp -d)
  cp "$here/target/peekaboot-bench-app-0-SNAPSHOT.jar" "$context/app.jar"
  "$cli" build -f "$here/Dockerfile" --build-arg JAR=app.jar --label "org.peekaboot.bench.version=$peekaboot_version" \
    -t "peekaboot-bench-app:$tag" "$context"
  rm -rf "$context"
}

build baseline
build otel -Potel
build peekaboot -Ppeekaboot
