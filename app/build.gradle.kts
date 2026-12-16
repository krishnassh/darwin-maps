import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release builds use KEYSTORE (key alias "release") when given, else the debug key.
val releaseKeystore = System.getenv("KEYSTORE")

// -Pabi=arm64-v8a builds just that architecture, which is much quicker.
val buildAbis = providers.gradleProperty("abi").orNull?.split(',')
    ?: listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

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
        versionCode = 3
        versionName = "0.0.3"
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    // One APK per architecture, plus a universal one that runs on all of them.
    splits {
        abi {
            isEnable = true
            reset()
            include(*buildAbis.toTypedArray())
            isUniversalApk = buildAbis.size > 1
        }
    }

    lint {
        checkReleaseBuilds = false
    }

    buildFeatures {
        compose = true
    }

    // The server is executed, so it has to be unpacked onto disk when installed.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

/**
 * Cross-compiles server/ for each architecture. It is an executable, but is named like a
 * library so that it is packaged and unpacked as one. Needs Go and the Android NDK.
 */
abstract class BuildServer : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val serverDir: DirectoryProperty

    @get:Input
    abstract val ndk: Property<String>

    @get:Input
    abstract val abis: ListProperty<String>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun build() {
        val os = System.getProperty("os.name").lowercase()
        val windows = "windows" in os
        val host = when {
            windows -> "windows-x86_64"
            "mac" in os -> "darwin-x86_64"
            else -> "linux-x86_64"
        }
        val compilers = File(ndk.get(), "toolchains/llvm/prebuilt/$host/bin")
        // Android architecture to Go's name for it and the NDK's compiler.
        val targets = mapOf(
            "arm64-v8a" to ("arm64" to "aarch64-linux-android"),
            "armeabi-v7a" to ("arm" to "armv7a-linux-androideabi"),
            "x86" to ("386" to "i686-linux-android"),
            "x86_64" to ("amd64" to "x86_64-linux-android"),
        )
        for ((abi, target) in targets.filterKeys { it in abis.get() }) {
            val (goArch, triple) = target
            val binary = output.get().file("$abi/libserver.so").asFile
            execOperations.exec {
                workingDir = serverDir.get().asFile
                // cgo makes Go resolve names through Android, which it can't do by itself.
                environment("CGO_ENABLED", "1")
                environment("GOOS", "android")
                environment("GOARCH", goArch)
                environment("GOARM", "7")
                // 26 is minSdk.
                environment("CC", File(compilers, "${triple}26-clang" + if (windows) ".cmd" else ""))
                commandLine(
                    "go", "build", "-trimpath",
                    // Newer phones have 16 KB memory pages.
                    "-ldflags=-s -w -extldflags=-Wl,-z,max-page-size=16384",
                    "-o", binary.absolutePath, ".",
                )
            }
        }
    }
}

androidComponents {
    onVariants { variant ->
        val name = "buildServer" + variant.name.replaceFirstChar { it.uppercase() }
        val server = tasks.register<BuildServer>(name) {
            this.abis.set(buildAbis)
            serverDir.set(rootProject.layout.projectDirectory.dir("server"))
            sources.from(rootProject.fileTree("server") { include("*.go", "go.mod", "go.sum") })
            ndk.set(
                providers.environmentVariable("ANDROID_NDK_HOME").orElse(
                    sdkComponents.ndkDirectory.map { it.asFile.absolutePath }))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(server, BuildServer::output)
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
    // The OpenGL build: the default one requires Vulkan, which some phones lack.
    implementation("org.maplibre.gl:android-sdk-opengl:13.8.0")
    // MapLibre's HTTP client, used to answer its requests from the embedded server.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
