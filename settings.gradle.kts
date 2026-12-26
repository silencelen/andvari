pluginManagement {
    // Every plugin this build applies is published on Maven Central, or on Google's repository for the Android
    // plugins, and gradle/verification-metadata.xml records the sums of those copies. The Gradle Plugin Portal is not
    // listed: for several of these plugins it serves a marker file of its own, different from Central's, so a build
    // that turned to the portal while Central did not answer failed its dependency verification.
    repositories {
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "andvari"

include(":core")
include(":server")
// -PandvariNoAndroid=true leaves the Android app out of the build. The Windows release builds pass it (the desktop
// installer and the update-signer, scripts/build-windows.ps1 and the release script beside it): they run on the machine
// that holds the signing key, where no plugin that only the Android app applies (Paparazzi, for its screen images) is
// to be resolved or run. Every other build leaves it unset. scripts/ci/no-android-build.test.sh checks both.
if (providers.gradleProperty("andvariNoAndroid").orNull != "true") include(":app-android")
// A debug-only test app with one sign-in form, for checking autofill by hand on a phone. It is in the build only when
// asked for with -PandvariFillTarget=true, so no other build (CI, the releases, the dependency run) configures it.
if (providers.gradleProperty("andvariFillTarget").orNull == "true") include(":tools:fill-target")
include(":app-desktop")
include(":tools:vector-gen")
include(":tools:recovery-cli")
include(":tools:backup-cli")
include(":tools:andvari-cli")
// The hostile-server harness: tests only. An image build copies only the modules it needs, so this one may be absent.
if (file("tools/hostile-harness").isDirectory) include(":tools:hostile-harness")
include(":tools:update-signer")
// The iOS UI tests' seeding tool. An image build copies only the modules it needs, so this one may be absent.
if (file("tools/uitest-seed").isDirectory) include(":tools:uitest-seed")
