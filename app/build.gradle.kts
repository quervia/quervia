import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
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

// CI's device tests set this: Android runs the code of a debuggable app a fifth slower, and testers have one that is not
// debuggable. BuildConfig.DEBUG stays true, so the tests check the same as everywhere.
val notDebuggable = providers.gradleProperty("querviaNotDebuggable").orNull == "true"

android {
    namespace = "de.quervia.app"
    // 37.1 for Compose 1.13+ and Lifecycle 2.11+ (AAR metadata).
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    defaultConfig {
        // Fixed once the first tester APK is out: a new id is a new app (docs/release.md).
        applicationId = "de.quervia.app"
        minSdk = 26
        // Google Play takes new apps and updates only with targetSdk 36 or higher since 31.08.2026 (docs/play.md).
        targetSdk = 36
        versionCode = 7
        versionName = "0.5.0"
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
            isDebuggable = !notDebuggable
            if (notDebuggable) buildConfigField("boolean", "DEBUG", "true")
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
        resValues = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    // app/lint.xml switches off, with the reason, what the app does on purpose.
    lint { warningsAsErrors = true }
    // What layout tests share on the JVM and on the device. Each side brings the functions that differ, such as turnTo and
    // setFontScale, under the same names, so a test moves from one to the other as it is.
    sourceSets {
        named("test") { kotlin.srcDir("src/androidTest/shared") }
        named("androidTest") { kotlin.srcDir("src/androidTest/shared") }
    }
    // Robolectric reads the app's resources for the car screen's icons.
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // One process per device test: a test hung in the emulator's graphics driver can then be ended from outside
        // (.claude/hang-guard.sh) without taking the rest of the run with it.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.maplibre.gl:android-sdk:13.8.0")
    // Same version MapLibre ships at runtime; the app hands MapLibre its client (TileLifetime.kt).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // One coroutines version for the app and its unit tests, so the tests run the coroutines the app ships.
    implementation(platform("org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.11.0"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android")
    // Android Auto: Google's open-source template library; no Play services, no network of its own.
    implementation("androidx.car.app:app:1.8.0")
    // Opening hours of places: Simon Poole's parser for OSM's opening_hours syntax (MIT, pure Java, no network).
    implementation("ch.poole:OpeningHoursParser:0.29.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation(platform("org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.11.0"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test")
    // The car screen and its link to Android Auto run on the JVM against Google's test host.
    testImplementation("androidx.car.app:app-testing:1.8.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // Layouts run on the JVM: Robolectric draws Compose natively, so a cut-off line shows in seconds.
    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    // The car's session and map on an imitated car display. Robolectric is for the JVM; on a device Espresso would mistake it for one.
    androidTestImplementation("androidx.car.app:app-testing:1.8.0") { exclude(group = "org.robolectric") }
    androidTestUtil("androidx.test:orchestrator:1.6.1")
    // Compose pulls in Espresso 3.5, which fails on Android 17 (InputManager.getInstance no longer exists).
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// InOneTurnTest reads the sources of the device tests; without this Gradle would not run it again when only they changed.
tasks.withType<Test>().configureEach { inputs.dir("src/androidTest").withPathSensitivity(PathSensitivity.RELATIVE) }

// Lint's short check for releases would also run with every build of a debug app that is not debuggable; lintDebug checks that app.
tasks.configureEach { if (name.contains("lintVital", ignoreCase = true) && name.contains("Debug")) enabled = false }

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt.yml"))
    baseline = rootProject.file("config/detekt-baseline.xml")
    source.setFrom("src/main/java", "src/test/java", "src/androidTest/java", "src/androidTest/shared")
}
