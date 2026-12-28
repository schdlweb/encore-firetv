plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Set before Android resolves paths to its default ProGuard rules.
layout.buildDirectory = file("build.nosync")

android {
    namespace = "app.encore.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.encore.tv"
        minSdk = 26 // Fire OS 7+; the 4K Plus runs Fire OS 8 (API 30)
        targetSdk = 34
        versionCode = 22
        versionName = "0.3.19"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") } // Fire TV hardware; drops x86 native libs
    }

    signingConfigs {
        // A fixed key kept in this folder (not in Git), so updates install over the previous build.
        // Without it, builds are signed with the computer's own debug key.
        if (file("encore-local.keystore").exists()) create("local") {
            storeFile = file("encore-local.keystore")
            storePassword = "encorelocal"
            keyAlias = "encore"
            keyPassword = "encorelocal"
        }
    }

    buildTypes {
        release {
            // -PtestCopy: a copy that installs beside the real app, with its own data, to try things on a TV.
            if (project.hasProperty("testCopy")) applicationIdSuffix = ".test"
            // A temporary hardware check can coexist with an existing .test installation.
            val deviceCheck = providers.gradleProperty("deviceCheck").isPresent
            if (deviceCheck) applicationIdSuffix = ".review.test"
            isMinifyEnabled = !deviceCheck
            isShrinkResources = !deviceCheck
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("local") ?: signingConfigs.getByName("debug")
        }
        debug {
            signingConfig = signingConfigs.findByName("local") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        // Robolectric's Android copy goes in the self-contained toolchain, not the home folder.
        all { it.systemProperty("maven.repo.local", rootProject.file(".toolchain.nosync/m2").absolutePath) }
    }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.07.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3") // text fields (TV material has none)
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended") // player icons; R8 keeps only those used
    implementation("androidx.tv:tv-material:1.0.0")
    implementation("androidx.core:core-ktx:1.16.0")
    // Applies the Compose/Media3 baseline profiles on sideloaded installs (no Play Store to do it).
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")

    val media3 = "1.8.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // DTS / TrueHD / other audio the Fire TV can't decode itself.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")
    // libass: ASS/SSA subtitles with their full styling (built for Media3 1.8.0).
    // libass (native) and its Kotlin API. The Media3 glue (io.github.peerless2012.ass.media) is in
    // app/src/main/java, modified to pre-render subtitles on several cores; see THIRD_PARTY.md.
    implementation("io.github.peerless2012:ass-kt:0.5.1")
    implementation("androidx.media3:media3-effect:$media3")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.coil-kt:coil-compose:2.7.0")

    testImplementation("junit:junit:4.13.2")
    // Presses remote buttons on real screens' rows and cards, on this Mac (no emulator).
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation(composeBom)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
