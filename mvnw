#!/bin/sh
# Minimal Maven wrapper for this repo (original script, not the Apache
# wrapper). Pins the Maven version so `mvn` is the same everywhere:
# local runs, CI, and the next contributor's laptop.
#
# Usage: ./mvnw <maven args>   (e.g. ./mvnw -B clean verify)
# The first run downloads Maven 3.9.9 from Maven Central into
# $HOME/.m2/wrapper and verifies its SHA-512 before unpacking; later
# runs reuse it. Set MAVEN_WRAPPER_HOME to change the install dir, or
# MAVEN_WRAPPER_USE_SYSTEM_MVN=1 to use a system `mvn` instead.
# Requires: curl or wget, tar, sha512sum, and a JDK 21 (JAVA_HOME or
# java on PATH — Maven itself needs Java to run).
set -eu

MAVEN_VERSION="3.9.9"
MAVEN_SHA512="a555254d6b53d267965a3404ecb14e53c3827c09c3b94b5678835887ab404556bfaf78dcfe03ba76fa2508649dca8531c74bca4d5846513522404d48e8c4ac8b"
MAVEN_DIST_URL="https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${MAVEN_VERSION}/apache-maven-${MAVEN_VERSION}-bin.tar.gz"

if [ "${MAVEN_WRAPPER_USE_SYSTEM_MVN:-}" = "1" ]; then
  exec mvn "$@"
fi

WRAPPER_HOME="${MAVEN_WRAPPER_HOME:-$HOME/.m2/wrapper}"
INSTALL_DIR="${WRAPPER_HOME}/apache-maven-${MAVEN_VERSION}"
MVN="${INSTALL_DIR}/bin/mvn"

if [ ! -x "$MVN" ]; then
  echo "mvnw: installing Maven ${MAVEN_VERSION} into ${INSTALL_DIR} ..." >&2
  TMP_DIR="$(mktemp -d)"
  trap 'rm -rf "$TMP_DIR"' EXIT INT TERM
  ARCHIVE="${TMP_DIR}/apache-maven-${MAVEN_VERSION}-bin.tar.gz"
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL -o "$ARCHIVE" "$MAVEN_DIST_URL"
  elif command -v wget >/dev/null 2>&1; then
    wget -q -O "$ARCHIVE" "$MAVEN_DIST_URL"
  else
    echo "mvnw: need curl or wget to download Maven" >&2
    exit 1
  fi
  ACTUAL_SHA512="$(sha512sum "$ARCHIVE" | awk '{print $1}')"
  if [ "$ACTUAL_SHA512" != "$MAVEN_SHA512" ]; then
    echo "mvnw: SHA-512 mismatch for ${MAVEN_DIST_URL}" >&2
    echo "mvnw: expected ${MAVEN_SHA512}" >&2
    echo "mvnw: actual   ${ACTUAL_SHA512}" >&2
    exit 1
  fi
  mkdir -p "$WRAPPER_HOME"
  tar -xzf "$ARCHIVE" -C "$WRAPPER_HOME"
  if [ ! -x "$MVN" ]; then
    echo "mvnw: unpacked Maven has no bin/mvn at ${MVN}" >&2
    exit 1
  fi
  echo "mvnw: Maven ${MAVEN_VERSION} installed." >&2
fi

exec "$MVN" "$@"
