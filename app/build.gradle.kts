plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.editforge.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.editforge"
        minSdk = 26
        targetSdk = 36
        versionCode = 23
        versionName = "0.13.0"
    }

    signingConfigs {
        // Committed debug keystore (standard public "android" password) so APKs built anywhere
        // install over each other. A Play Store release needs its own key kept in CI secrets.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug { signingConfig = signingConfigs.getByName("debug") }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    testOptions { unitTests.isIncludeAndroidResources = true }

    // The editor UI is shared with the Windows app.
    sourceSets["main"].kotlin.directories.add("../ui-shared/src")
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(libs.media3.frames)
    testImplementation(libs.junit)
    // Runs the real import and preview code on the JVM (no emulator here): catches crashes before a phone does.
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.7.0")
}

// Robolectric downloads its Android runtime itself; where Maven Central is blocked, point it at a mirror
// with -Peditforge.robolectricRepo=https://…/maven2/
tasks.withType<Test>().configureEach {
    (project.findProperty("editforge.robolectricRepo") as String?)?.let { systemProperty("robolectric.dependency.repo.url", it) }
}
