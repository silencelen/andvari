#!/usr/bin/env bash
# The Java 17 that Gradle runs on in the hosted workflows: one fixed Eclipse Temurin archive for each kind of runner,
# from its GitHub release, pinned by SHA-256. An archive with another hash stops the job before any of it is unpacked.
#
# To move to another Java 17, change both file names, both hashes and the release in the address here, and the desktop
# app's pin (app-desktop/release-jdk.properties) in the same commit. Before a hash goes in, check its archive by hand:
#   - its SHA-256 is the one that Adoptium publishes beside it, and the one that GitHub shows for the file;
#   - GitHub's dates show that nobody has replaced the file since the release came out;
#   - its signature is good, by Adoptium's key with the fingerprint 3B04D753C9050D9A5D343F39843C48A565F8F04B. If that
#     key ever changes, take the new fingerprint from somewhere other than the release.
# scripts/ci/java-17.test.sh checks this script, and that every job that runs Gradle takes its Java from here.
set -euo pipefail

case "$(uname -sm)" in
  "Darwin arm64")
    FILE=OpenJDK17U-jdk_aarch64_mac_hotspot_17.0.21.1_2.tar.gz
    SHA256=2a88ccb044a8fb00957be93245da6357c11b55717511509d147cbcc5d93b2109
    INNER=/Contents/Home ;;
  "Linux x86_64")
    FILE=OpenJDK17U-jdk_x64_linux_hotspot_17.0.21.1_2.tar.gz
    SHA256=0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4
    INNER= ;;
  *) echo "no Java 17 is pinned for $(uname -sm)" >&2; exit 1 ;;
esac
URL="https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/$FILE"

ARCHIVE="$RUNNER_TEMP/$FILE"
echo "Java 17 from $URL"
curl --proto '=https' --proto-redir '=https' --connect-timeout 30 --max-time 900 -sSfL --retry 3 -o "$ARCHIVE" "$URL"
echo "$SHA256  $ARCHIVE" | shasum -a 256 -c -

mkdir "$RUNNER_TEMP/java-17"
tar -xzf "$ARCHIVE" -C "$RUNNER_TEMP/java-17" --strip-components=1
JAVA_HOME="$RUNNER_TEMP/java-17$INNER"
"$JAVA_HOME/bin/java" -version
# Gradle uses the Java that runs it: it looks for no other one on the runner and downloads none.
mkdir -p "$HOME/.gradle"
printf 'org.gradle.java.installations.auto-%s=false\n' detect download >> "$HOME/.gradle/gradle.properties"
echo "JAVA_HOME=$JAVA_HOME" >> "$GITHUB_ENV"
echo "$JAVA_HOME/bin" >> "$GITHUB_PATH"
