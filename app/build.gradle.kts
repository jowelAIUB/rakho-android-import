plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kover)
    // Screenshot tests on Robolectric (issue #58). Goldens live in src/test/screenshots.
    alias(libs.plugins.roborazzi)
}

roborazzi {
    outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
}

android {
    namespace = "app.rakho"
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        applicationId = "app.rakho"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = (findProperty("rakho.versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("rakho.versionName") as String?) ?: "0.1.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing comes only from the protected release workflow environment.
    // Pull requests never see these values, so their release builds stay unsigned.
    val keystore = System.getenv("RAKHO_UPLOAD_KEYSTORE")
    // Preview builds for testers: signed with a dedicated preview key when the workflow provides
    // one, so each new preview installs over the last. Without it they fall back to the debug key.
    val previewKeystore = System.getenv("RAKHO_PREVIEW_KEYSTORE")
    signingConfigs {
        if (previewKeystore != null) {
            create("preview") {
                storeFile = file(previewKeystore)
                storePassword = System.getenv("RAKHO_PREVIEW_STORE_PASSWORD")
                keyAlias = System.getenv("RAKHO_PREVIEW_KEY_ALIAS")
                keyPassword = System.getenv("RAKHO_PREVIEW_KEY_PASSWORD")
            }
        }
        if (keystore != null) {
            create("upload") {
                storeFile = file(keystore)
                storePassword = System.getenv("RAKHO_UPLOAD_STORE_PASSWORD")
                keyAlias = System.getenv("RAKHO_UPLOAD_KEY_ALIAS")
                keyPassword = System.getenv("RAKHO_UPLOAD_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystore != null) signingConfig = signingConfigs.getByName("upload")
        }
        // Release code and shrinking, installable beside Play builds, for tester feedback.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            matchingFallbacks += "release"
            signingConfig = if (previewKeystore != null) signingConfigs.getByName("preview") else signingConfigs.getByName("debug")
        }
    }

    // Preview uses the release build hooks: no failure injection.
    sourceSets.getByName("preview").kotlin.directories += "src/release/kotlin"

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = true
        // Newer versions are tracked by Dependabot, not by failing every build. targetSdk stays at the
        // level Play requires (36) until Android 17 behaviour is tested; see docs/build-and-support.md.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }

    // Users can switch to Bangla in the app, so every language must be installed: without this,
    // Play's per-language splits would ship only the phone's language.
    bundle {
        language {
            enableSplit = false
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/LICENSE*")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":data"))
    implementation(project(":media"))

    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.transformer)
    implementation(libs.media3.ui.compose)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    // On-device caption translation (issue #106). Adds INTERNET for model downloads only.
    implementation(libs.mlkit.translate)
    // On-device captions from speech (issue #107). Beta; languages depend on the phone.
    implementation(libs.mlkit.speech)
    // Offline speech recognition on every phone, where Google's isn't there (issue #112).
    implementation(libs.vosk.android)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    // Robolectric with its native runtime: screenshot tests (issue #58) draw real pixels with
    // its native graphics. Room still runs on the bundled SQLite driver.
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqlite.bundled.jvm)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
}

kover {
    reports {
        verify {
            // Ratchet at the measured JVM coverage. Code that only runs on a device (codecs,
            // Transformer, services, UI) is exercised by the instrumented and end-to-end jobs.
            // Raise these numbers whenever coverage improves; never lower them.
            rule("app coverage does not regress") {
                bound { minValue = 11; coverageUnits = kotlinx.kover.gradle.plugin.dsl.CoverageUnit.LINE }
                bound { minValue = 6; coverageUnits = kotlinx.kover.gradle.plugin.dsl.CoverageUnit.BRANCH }
            }
        }
    }
}
