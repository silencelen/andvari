#!/usr/bin/env bash
# Self-test for gradle/java-17.sh, where the hosted workflows get their Java. No network: curl, uname and the archives
# are stand-ins made here. What is asserted:
#   1. every workflow job that runs Gradle takes its Java from that script first, and no workflow names another source
#      (setup-java or its settings, Temurin, Adoptium or JAVA_HOME);
#   2. the Linux archive is the one that the desktop app's pin names;
#   3. on each kind of runner the pinned archive is fetched over https only and unpacked, its Java is handed to the
#      steps that follow, and Gradle is told to use no other;
#   4. a changed archive, a cut one, the other runner's, a download that fails and a runner with no pin each stop the
#      job, with nothing unpacked and no Java handed on.
set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$REPO/gradle/java-17.sh"
FAILED=0
fail() { echo "    FAIL: $*" >&2; FAILED=1; }

WORK="$(mktemp -d)" && [ -d "$WORK" ] || { echo "java-17.test.sh: mktemp failed" >&2; exit 1; }
trap 'rm -rf "$WORK"' EXIT

# 1. The workflows, line by line. Capitals and small letters count the same. A name after two spaces is taken for a job.
# prepare.sh runs Gradle too.
shopt -s nocasematch
JOBS=0
for flow in "$REPO"/.github/workflows/*.y*ml; do
  name="${flow##*/}" job="" java=no
  while IFS= read -r line; do
    [[ "$line" =~ ^[[:space:]]*# ]] && continue
    [[ "$line" =~ ^"  "([a-z][a-z0-9_-]*):$ ]] && { job="${BASH_REMATCH[1]}"; java=no; }
    case "$line" in
      *setup-java* | *java-version* | *distribution:* | *temurin* | *adoptium* | *java_home*)
        fail "$name, job $job: a Java from somewhere else: $line" ;;
      *"run: bash gradle/java-17.sh") java=yes; JOBS=$((JOBS + 1)) ;;
      *" key: "*) ;;
      *./gradlew* | *app-ios/scripts/prepare.sh*)
        [ "$java" = yes ] || fail "$name, job $job: Gradle runs with no Java from gradle/java-17.sh before it: $line" ;;
    esac
  done < "$flow"
done
shopt -u nocasematch
[ "$JOBS" -gt 0 ] || fail "no workflow job takes its Java from gradle/java-17.sh"

[ -f "$SCRIPT" ] || { fail "there is no gradle/java-17.sh"; exit 1; }
# pin <archive>: the hash on the line under the archive's name.
pin() { grep -A1 "FILE=OpenJDK17U-jdk_$1_hotspot" "$SCRIPT" | grep -o 'SHA256=[0-9a-f]\{64\}$' | cut -d= -f2; }
MAC="$(pin aarch64_mac)" LINUX="$(pin x64_linux)"
if [ -z "$MAC" ] || [ -z "$LINUX" ]; then fail "gradle/java-17.sh has no SHA-256 under an archive's name"; exit 1; fi

# 2. The desktop app's installers bundle the same Java. The two pins move together.
DESKTOP="$(grep '^sha256\.linux-x64=' "$REPO/app-desktop/release-jdk.properties" | cut -d= -f2)"
[ "$LINUX" = "$DESKTOP" ] || fail "app-desktop/release-jdk.properties pins another Linux archive: ${DESKTOP:-none}"

# archive <name> <the folder in it where Java lives>: shaped like Adoptium's, with a stand-in for java.
archive() {
  mkdir -p "$WORK/$1/jdk-17$2/bin"
  printf '#!/bin/sh\necho "stand-in java $*"\n' > "$WORK/$1/jdk-17$2/bin/java"
  chmod +x "$WORK/$1/jdk-17$2/bin/java"
  tar -czf "$WORK/$1.tar.gz" -C "$WORK/$1" jdk-17
}
archive mac /Contents/Home
archive linux ""
cp "$WORK/mac.tar.gz" "$WORK/changed.tar.gz"
echo "one line more" >> "$WORK/changed.tar.gz"
head -c 120 "$WORK/mac.tar.gz" > "$WORK/cut.tar.gz"

mkdir "$WORK/bin"
cat > "$WORK/bin/uname" <<'SH'
#!/bin/sh
echo "$RUNNER"
SH
# This curl notes what it was given, the address last, and writes the archive that the case names. With none it fails,
# as on a 404.
cat > "$WORK/bin/curl" <<'SH'
#!/usr/bin/env bash
out="" last=""
for arg in "$@"; do
  [ "$last" = -o ] && out="$arg"
  last="$arg"
done
printf '%s\n' "$@" > "$ASKED"
[ -n "$ANSWER" ] || { echo "curl: (22) The requested URL returned error: 404" >&2; exit 22; }
cp "$ANSWER" "$out"
SH
chmod +x "$WORK/bin/uname" "$WORK/bin/curl"

# The script as it stands, but with the hashes of the two archives made here in place of its own.
hash_of() { shasum -a 256 "$WORK/$1.tar.gz" | cut -d' ' -f1; }
COPY="$(cat "$SCRIPT")"
COPY="${COPY/$MAC/$(hash_of mac)}"
COPY="${COPY/$LINUX/$(hash_of linux)}"
printf '%s\n' "$COPY" > "$WORK/java-17.sh"

# run <runner> <the archive its download gives, or nothing>: runs the script with a home folder of its own, so Gradle's
# settings go there.
run() {
  rm -rf "${WORK:?}/run"
  mkdir "$WORK/run"
  : > "$WORK/run/env"
  : > "$WORK/run/path"
  RUNNER="$1" ANSWER="${2:+$WORK/$2.tar.gz}" ASKED="$WORK/run/asked" RUNNER_TEMP="$WORK/run" HOME="$WORK/run/its-home" \
    GITHUB_ENV="$WORK/run/env" GITHUB_PATH="$WORK/run/path" PATH="$WORK/bin:$PATH" \
    bash "$WORK/java-17.sh" > "$WORK/run/log" 2>&1
}

# 3. takes <runner> <its archive> <the folder in it where Java lives> <the runner's name in the archive's address>
RELEASE="https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17."
NO_OTHER="$(printf 'org.gradle.java.installations.auto-%s=false\n' detect download)"
takes() {
  local home="$WORK/run/java-17$3" env path asked gradle
  run "$1" "$2" || { fail "$1: its pinned archive is refused: $(cat "$WORK/run/log")"; return; }
  env="$(cat "$WORK/run/env")" path="$(cat "$WORK/run/path")" asked="$(tail -n 1 "$WORK/run/asked")"
  gradle="$(cat "$WORK/run/its-home/.gradle/gradle.properties")"
  [ "$env" = "JAVA_HOME=$home" ] || fail "$1: the steps that follow get another JAVA_HOME: $env"
  [ "$path" = "$home/bin" ] || fail "$1: the steps that follow get another java on their path: $path"
  grep -qx 'stand-in java -version' "$WORK/run/log" || fail "$1: the unpacked java was not started"
  [[ "$asked" == "$RELEASE"*"/OpenJDK17U-jdk_$4_hotspot_17."*.tar.gz ]] || fail "$1: another address was asked: $asked"
  [ "$(grep -A1 -x -e --proto -e --proto-redir "$WORK/run/asked" | grep -cx '=https')" = 2 ] ||
    fail "$1: the download may leave https"
  [ "$gradle" = "$NO_OTHER" ] || fail "$1: Gradle may use another Java: $gradle"
}
takes "Darwin arm64" mac /Contents/Home aarch64_mac
takes "Linux x86_64" linux "" x64_linux

# 4. stops <what is wrong> <runner> <the archive its download gives, or nothing>
stops() {
  run "$2" "$3" && fail "$1: the job goes on"
  [ ! -e "$WORK/run/java-17" ] || fail "$1: something was unpacked"
  if [ -s "$WORK/run/env" ] || [ -s "$WORK/run/path" ]; then fail "$1: a Java was handed on"; fi
}
stops "a changed archive" "Darwin arm64" changed
stops "a cut archive" "Darwin arm64" cut
stops "the other runner's archive" "Linux x86_64" mac
stops "a download that fails" "Linux x86_64" ""
stops "a runner with no pin" "Linux aarch64" linux
[ ! -e "$WORK/run/asked" ] || fail "a runner with no pin: something was fetched"

[ "$FAILED" = 0 ] || exit 1
echo "    $JOBS workflow jobs take their Java from gradle/java-17.sh, which stops at any archive but the pinned one"
