#!/usr/bin/env bash
# Everything Xcode needs before `xcodegen generate`: libsodium, the Kotlin framework for one
# Kotlin target (iosArm64 or iosSimulatorArm64), and the Safari extension's web files.
# macOS only. Usage: app-ios/scripts/prepare.sh <kotlin target>
set -euo pipefail
TARGET="${1:?usage: prepare.sh iosArm64|iosSimulatorArm64}"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$REPO"

scripts/ci/build-libsodium-ios.sh
Capitalized="$(printf '%s' "${TARGET:0:1}" | tr '[:lower:]' '[:upper:]')${TARGET:1}"
./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx5g ":core:linkReleaseFramework${Capitalized}"

# UITEST=1 (the UI-test workflow only): the Safari files are the UI-test build, which adds the test site's stand-in
# payment provider to the card-entry origins (extension/build.mjs). Every other caller gets the release files, which
# ios-unsigned.yml checks name no test domain.
# CARDFILL=1 (the UI tests and the card-preview build): the Safari extension fills cards into pages. Without it, as for
# the App Store build (owner decision 2026-11-14), it fills none, and its worker does not even carry the card path
# (extension/src/cardfillflag.ts; build.mjs and ios-unsigned.yml check).
( cd extension && npm ci --no-audit --no-fund && RELEASE=1 TARGET=safari UITEST="${UITEST:-0}" CARDFILL="${CARDFILL:-0}" node build.mjs )
WEB="$REPO/app-ios/AndvariSafari/web"
rm -rf "$WEB"
mkdir -p "$WEB"
cp -R extension/dist/. "$WEB/"
# Desktop install notes and Chrome's offscreen clipboard document are not part of the Safari build.
rm -f "$WEB/INSTALL.txt" "$WEB/offscreen.html" "$WEB/offscreen.js"
# The app reads the public instance's spec from the root of its bundle when it starts (IosAppSeam.bundledSpec): its
# join base, the address the app's invite links are known by, comes from there. The Andvari target takes every file of
# app-ios/Andvari, and Xcode copies a plain file of it to the bundle's root. The copy is ignored by git, so
# spec/public-instance.json stays the one source; ios-unsigned.yml checks the built app carries it unchanged.
cp spec/public-instance.json app-ios/Andvari/public-instance.json
