import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// EditForge for Windows: Compose Desktop on the shared :core, with the UI in ../ui-shared
// compiled into both this app and the Android app.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    sourceSets.named("main") { kotlin.srcDir("../ui-shared/src") }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.kotlinx.coroutines.swing)
    testImplementation(libs.junit)
    testImplementation(compose.desktop.uiTestJUnit4)
}

compose.desktop {
    application {
        mainClass = "com.editforge.desktop.MainKt"
        nativeDistributions {
            modules("java.instrument", "jdk.unsupported", "java.naming")
            targetFormats(TargetFormat.Exe, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "EditForge"
            packageVersion = "0.10.1"
            description = "Edit on your PC and phone at the same time."
            vendor = "EditForge"
            windows {
                iconFile.set(project.file("icons/editforge.ico"))
                menuGroup = "EditForge"
                upgradeUuid = "b6f1d6f4-7a0e-4f63-9b8e-4b1f2d8c5e21"
                shortcut = true
                dirChooser = true
            }
            linux { iconFile.set(project.file("icons/editforge.png")) }
            // CI downloads FFmpeg into appResources/windows-x64/ffmpeg; this puts it in the installer,
            // where the app finds it through compose.application.resources.dir.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("appResources"))
        }
    }
}

tasks.test {
    // Print assertion messages in the build log, so a CI failure says what went wrong.
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; events("failed") }
    // Fail on FFmpeg filters the bundled LGPL build lacks, even when the FFmpeg here is a GPL build.
    systemProperty("editforge.lgplOnly", "true")
    // ./gradlew :desktop:test -Peditforge.shots=/some/dir saves UI screenshots.
    providers.gradleProperty("editforge.bench").orNull?.let { systemProperty("editforge.bench", it) }
    providers.gradleProperty("editforge.shots").orNull?.let { systemProperty("editforge.shots", it) }
}
