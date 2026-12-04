plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
    id("com.chaquo.python")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.supaspeed.pro"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.supaspeed.pro"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.2.6"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // ROUND 10 — the ndk abiFilters block was removed: it conflicts
        // with the splits block below (Gradle: "abiFilters cannot be
        // present when splits abi filters are set"). The splits block
        // already restricts the build to arm64-v8a.
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // ROUND 10 — smaller APK: one APK per ABI, arm64-v8a only. The old
    // universal APK shipped native libraries for 4 ABIs (Chaquopy) + 2
    // (ffmpeg-kit), which is most of the 67 MB. Nearly every modern
    // phone is arm64-v8a, so the single arm64 APK is much smaller and
    // still installs on his phone. The workflow uploads the arm64 APK.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Embedded Python (Chaquopy) + yt-dlp: the download engine resolves real
// video URLs through yt-dlp, exactly like the original VidFlix approach.
// NOTE: Chaquopy is free for open-source apps; a commercial licence is
// required for closed-source distribution — see README.
// (Chaquopy 15 registers the top-level "python" extension as
// ChaquopyExtension; version/pip live on its defaultConfig PythonExtension,
// and the Kotlin DSL accessor is not generated, so configure<> is used.)
configure<com.chaquo.python.ChaquopyExtension> {
    defaultConfig {
        version = "3.11"
        pip {
            install("yt-dlp")
        }
    }
}

dependencies {
    val composeBom = "2024.09.00"
    implementation(platform("androidx.compose:compose-bom:$composeBom"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.navigation:navigation-compose:2.8.0")

    // Media3 / ExoPlayer — custom in-app player (PlayerManager / PlayerScreen).
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")

    // Room — persistent download task store (pause/resume across restarts).
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // DataStore — user settings + Watch Later.
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Images.
    implementation("io.coil-kt:coil-compose:2.7.0")

    // HTTP — chunked parallel downloader (Range requests).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // FFmpegKit (min) — merges a video-only stream + an audio-only stream
    // into one file with audio (stream copy, no re-encode) for 1080p/4K
    // downloads. NOTE: the original com.arthenica:ffmpeg-kit-*:6.0-2
    // binaries were removed from Maven Central on 1 Apr 2025 (FFmpegKit was
    // retired Jan 2025). dev.ffmpegkit-maintained is the maintained drop-in
    // continuation: same package (com.arthenica.ffmpegkit), same API, same
    // artifact names, 16 KB-page aligned. The "min" package is bare FFmpeg
    // (no external codecs) — all a "-c copy" merge needs. It ships
    // arm64-v8a + x86_64 only; on other ABIs the merge reports a clean
    // failure instead of crashing (see MediaMerger).
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-min:6.0.3")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
