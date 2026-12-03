plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.shadow)
    application
}

kotlin {
    jvmToolchain(17)
}

// TEST TOOL, never shipped: seeds a throwaway server for the iOS UI tests (.github/workflows/ios-uitest.yml).
// It is an ordinary client: every step is a command of andvari-cli, run in this tool's process (enrol links, items).
dependencies {
    implementation(project(":core"))
    implementation(project(":tools:andvari-cli"))
    implementation(libs.kotlinx.serialization.json)
}

application {
    mainClass.set("io.silencelen.andvari.uitestseed.MainKt")
}

tasks.shadowJar {
    archiveBaseName.set("andvari-uitest-seed")
    archiveClassifier.set("")
    mergeServiceFiles()
}
