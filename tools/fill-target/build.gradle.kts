// A debug-only test app with one sign-in form whose fields carry autofill hints. It is a target for checking
// autofill by hand on a phone. It is never part of a release or a store build.
plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinAndroid)
}

android {
    namespace = "org.example.filltarget"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.example.filltarget"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        getByName("debug") {
            // The repository's checked-in debug keystore, the same one the Android app's debug build falls back to.
            storeFile = rootProject.file("app-android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// No release build: every release task of this app is turned off, so only its debug app can be made. The release
// variant itself stays, because the Bouncy Castle pin (gradle/bcprov-pin.gradle.kts) checks every Android
// application's release class paths and fails a module that has none.
tasks.configureEach { if (name.contains("Release")) enabled = false }

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
