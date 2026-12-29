#!/usr/bin/env sh
# Safe local launcher. This source archive does not include gradle-wrapper.jar.
# Use a separately installed Gradle 8.9 rather than downloading an unpinned binary.
set -eu
if ! command -v gradle >/dev/null 2>&1; then
  echo "Gradle 8.9 is required on PATH; no unverified distribution will be downloaded." >&2
  exit 127
fi
VERSION=$(gradle --version | sed -n 's/^Gradle \([0-9][^ ]*\)$/\1/p' | head -n 1)
if [ "$VERSION" != "8.9" ]; then
  echo "Expected Gradle 8.9, found ${VERSION:-unknown}." >&2
  exit 2
fi
exec gradle "$@"
