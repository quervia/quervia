import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jlleitschuh.gradle.ktlint")
    id("io.gitlab.arturbosch.detekt")
}
// Own release key, never checked in: keystore.properties in the project root, or the file named by
// -PquerviaKeystore (scripts/release-apk.sh). storeFile is relative to that file. Without a key the
// release build is signed with the local debug key, unless -PquerviaRequireReleaseKey is set.
val releaseKeyFile = providers.gradleProperty("querviaKeystore").map { file(it) }.getOrElse(rootProject.file("keystore.properties"))
val releaseKey = releaseKeyFile.takeIf { it.exists() }?.let { file ->
    Properties().also { properties -> file.inputStream().use { properties.load(it) } }
}
if (releaseKey == null && providers.gradleProperty("querviaRequireReleaseKey").isPresent) {
    throw GradleException("Kein Release-Schlüssel: $releaseKeyFile fehlt (siehe docs/release.md)")
}

check(!providers.gradleProperty("openMapsEndpoint").isPresent) {
    "-PopenMapsEndpoint is now -PquerviaEndpoint; without it the build would quietly fall back to the local endpoint."
}

android {
    namespace = "de.quervia.app"
    // 36 for the Live Update notification.
    compileSdk = 36
    defaultConfig {
        // Fixed once the first tester APK is out: a new id is a new app (docs/release.md).
        applicationId = "de.quervia.app"
        minSdk = 26
        // Google Play takes new apps and updates only with targetSdk 36 or higher since 31.08.2026 (docs/play.md).
        targetSdk = 36
        versionCode = 6
        versionName = "0.4.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField(
            "String",
            "DEFAULT_ENDPOINT",
            "\"" +
                providers.gradleProperty(
                    "querviaEndpoint"
                ).getOrElse("http://127.0.0.1:18750").replace("\\", "\\\\").replace("\"", "\\\"") +
                "\""
        )
    }
    signingConfigs {
        if (releaseKey != null) {
            create("release") {
                storeFile = releaseKeyFile.parentFile.resolve(releaseKey.getProperty("storeFile"))
                storePassword = releaseKey.getProperty("storePassword")
                keyAlias = releaseKey.getProperty("keyAlias")
                keyPassword = releaseKey.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        // Own id and name, so a development build sits next to the tester app and device tests never clear its data.
        debug {
            applicationIdSuffix = ".dev"
            resValue("string", "app_name", "Quervia Dev")
        }
        release {
            resValue("string", "app_name", "Quervia")
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    // Google Play's encrypted dependency report would make the APK and the bundle less reproducible; Quervia has no closed dependencies.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    // app/lint.xml switches off, with the reason, what the app does on purpose.
    lint { warningsAsErrors = true }
    // Robolectric reads the app's resources for the car screen's icons.
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // One process per device test: a test hung in the emulator's graphics driver can then be ended from outside
        // (.claude/hang-guard.sh) without taking the rest of the run with it.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }
}
dependencies {
    // Compose 1.12 on (BOM 2026.08.00) and Lifecycle 2.11 need Android Gradle plugin 9.1 and compileSdk 37.
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    // Users get Vulkan. The debug build, which the device tests run, draws with OpenGL ES: on the emulator's Vulkan driver two
    // live maps deadlock now and then. -PquerviaDebugVulkan puts the debug build on Vulkan like the release build.
    releaseImplementation("org.maplibre.gl:android-sdk:13.8.0")
    debugImplementation(
        "org.maplibre.gl:" +
            (if (providers.gradleProperty("querviaDebugVulkan").isPresent) "android-sdk" else "android-sdk-opengl") + ":13.8.0"
    )
    // One coroutines version for the app and its unit tests, so the tests run the coroutines the app ships.
    implementation(platform("org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.11.0"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android")
    // Android Auto: Google's open-source template library; no Play services, no network of its own.
    implementation("androidx.car.app:app:1.7.0")
    // Opening hours of places: Simon Poole's parser for OSM's opening_hours syntax (MIT, pure Java, no network).
    implementation("ch.poole:OpeningHoursParser:0.29.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation(platform("org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.11.0"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test")
    // The car screen and its link to Android Auto run on the JVM against Google's test host.
    testImplementation("androidx.car.app:app-testing:1.7.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    // Layouts run on the JVM: Robolectric draws Compose natively, so a cut-off line shows in seconds.
    testImplementation(platform("androidx.compose:compose-bom:2026.06.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.06.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestUtil("androidx.test:orchestrator:1.6.1")
    // Compose pulls in Espresso 3.5, which fails on Android 17 (InputManager.getInstance no longer exists).
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    // Same version MapLibre ships at runtime; the network test records every map request through it.
    androidTestImplementation("com.squareup.okhttp3:okhttp:4.12.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt.yml"))
    baseline = rootProject.file("config/detekt-baseline.xml")
    source.setFrom("src/main/java", "src/test/java", "src/androidTest/java")
}
