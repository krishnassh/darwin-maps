plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release builds use KEYSTORE (key alias "release") when given, else the debug key.
val releaseKeystore = System.getenv("KEYSTORE")

// CI numbers each nightly, so that it installs over the one before.
val nightlyVersionCode = System.getenv("NIGHTLY_VERSION_CODE")?.toInt()

android {
    namespace = "com.darwinmaps.app"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.darwinmaps.app"
        minSdk = 26
        targetSdk = 36
        // Written out, so that F-Droid can read them. Raise both before tagging a release.
        versionCode = 4
        versionName = "0.0.4"
        manifestPlaceholders["appName"] = "Darwin Maps"
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "release"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Strips unused code and resources, which is most of the APK.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        // The release build as an app of its own, installed beside it.
        create("nightly") {
            initWith(getByName("release"))
            applicationIdSuffix = ".nightly"
            manifestPlaceholders["appName"] = "Darwin Maps Nightly"
            matchingFallbacks += "release"
        }
    }

    // One APK per architecture, plus a universal one that runs on all of them.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = true
        }
    }

    // The renderer.
    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }

    lint {
        checkReleaseBuilds = false
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    onVariants(selector().withBuildType("nightly")) { variant ->
        variant.outputs.forEach { output ->
            output.versionName.set("nightly")
            nightlyVersionCode?.let(output.versionCode::set)
        }
    }
}

dependencies {
    val compose = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(compose)
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    // Installs the compile-ahead profiles of the app and its libraries, also when sideloaded.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    // Liquid glass.
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
}
