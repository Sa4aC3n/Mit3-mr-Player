plugins {
    id("com.android.application") version "8.6.1"
}

android {
    namespace = "com.omniplayer.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.omniplayer.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 102
        versionName = "1.0.2"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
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
            val ks = file("keystore/omniplayer-release.p12")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "OmniPlayer2026Universal"
                keyAlias = "omniplayer"
                keyPassword = "OmniPlayer2026Universal"
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            val relSign = signingConfigs.findByName("release")
            if (relSign?.storeFile?.exists() == true) {
                signingConfig = relSign
            }
        }
        debug {
            val relSign = signingConfigs.findByName("release")
            if (relSign?.storeFile?.exists() == true) {
                signingConfig = relSign
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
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
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES")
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
    // AndroidX Media3 ExoPlayer + All Container Extractors (MKV, MP4, AVI, FLV, TS/M2TS, VOB, WAV, FLAC, OGG/Opus, AC3, AMR, MIDI)
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.0")
    implementation("androidx.media3:media3-extractor:1.5.0")
    implementation("androidx.media3:media3-container:1.5.0")
    implementation("androidx.media3:media3-datasource:1.5.0")
    implementation("androidx.media3:media3-decoder:1.5.0")
    implementation("androidx.media3:media3-common:1.5.0")

    // Jellyfin Media3 FFmpeg Native Software Decoder (bundles libffmpegJNI.so with AC3, EAC3, DTS, TrueHD, FLAC, ALAC, Vorbis, Opus, PCM, MP3, AMR)
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")

    // Embedded LibMPV + Full FFmpeg Native Video/Audio/ASS Subtitle Engine (libmpv.so, libavcodec.so, libavformat.so, libavfilter.so, libass.so)
    implementation("dev.jdtech.mpv:libmpv:0.5.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
