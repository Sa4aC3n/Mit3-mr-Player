import java.util.Properties

plugins {
    id("com.android.application") version "8.6.1"
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun secretProp(key: String): String? =
    System.getenv(key)?.takeIf { it.isNotBlank() }
        ?: localProps.getProperty(key)?.takeIf { it.isNotBlank() }

android {
    namespace = "com.omniplayer.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.omniplayer.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 103
        versionName = "1.0.3"

        ndk {
            // Support 64-bit ARM, 32-bit ARM, and 64-bit x86 (tablets, ChromeOS, foldables)
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.srcDirs("src")
            res.srcDirs("res")
            assets.srcDirs("assets")
        }
        getByName("test") {
            java.srcDirs("test")
        }
    }

    signingConfigs {
        create("release") {
            val storePath = secretProp("SIGNING_STORE_FILE")
            val storePass = secretProp("SIGNING_STORE_PASSWORD")
            val alias = secretProp("SIGNING_KEY_ALIAS")
            val keyPass = secretProp("SIGNING_KEY_PASSWORD")
            if (storePath != null && storePass != null && alias != null && keyPass != null) {
                val ks = file(storePath)
                if (ks.exists()) {
                    storeFile = ks
                    storePassword = storePass
                    keyAlias = alias
                    keyPassword = keyPass
                    enableV1Signing = false
                    enableV2Signing = true
                    enableV3Signing = true
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relSign = signingConfigs.findByName("release")
            if (relSign?.storeFile?.exists() == true) {
                signingConfig = relSign
            }
        }
        debug {
            isMinifyEnabled = false
            val relSign = signingConfigs.findByName("release")
            if (relSign?.storeFile?.exists() == true) {
                signingConfig = relSign
            }
        }
    }

    bundle {
        abi { enableSplit = true }
        density { enableSplit = true }
        language { enableSplit = false } // Preserve in-app Arabic / English switcher across splits
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Required for Android 15/16 16 KB memory page-size compliant uncompressed .so loading
            useLegacyPackaging = false
            pickFirsts += setOf(
                "lib/**/libc++_shared.so",
                "lib/**/libffmpegJNI.so",
                "lib/**/libmpv.so",
                "lib/**/libavcodec.so",
                "lib/**/libavformat.so",
                "lib/**/libavfilter.so",
                "lib/**/libavutil.so",
                "lib/**/libswresample.so",
                "lib/**/libswscale.so"
            )
        }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/*.version",
                "kotlin/**",
                "DebugProbesKt.bin"
            )
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // Official AndroidX Activity & Core for EdgeToEdge.enable(), WindowInsetsCompat, and Predictive Back
    implementation("androidx.activity:activity:1.9.3")
    implementation("androidx.core:core:1.15.0")
    constraints {
        implementation("org.jetbrains.kotlin:kotlin-stdlib:2.0.21")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0")
        implementation("androidx.lifecycle:lifecycle-common:2.8.7")
        implementation("androidx.lifecycle:lifecycle-runtime:2.8.7")
        implementation("androidx.lifecycle:lifecycle-viewmodel:2.8.7")
        implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.8.7")
        implementation("androidx.lifecycle:lifecycle-livedata-core:2.8.7")
    }

    // AndroidX Media3 ExoPlayer + HLS/DASH Live Streams + All Container Extractors
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.0")
    implementation("androidx.media3:media3-extractor:1.5.0")
    implementation("androidx.media3:media3-container:1.5.0")
    implementation("androidx.media3:media3-datasource:1.5.0")
    implementation("androidx.media3:media3-decoder:1.5.0")
    implementation("androidx.media3:media3-common:1.5.0")

    // Jellyfin Media3 FFmpeg Native Software Decoder (16KB page-aligned libffmpegJNI.so)
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")

    // Embedded LibMPV + Full FFmpeg Native Video/Audio Engine (16KB page-aligned .so)
    implementation("dev.jdtech.mpv:libmpv:0.5.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
