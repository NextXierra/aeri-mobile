import java.io.File

plugins {
    id("com.android.application")
}

val ndkVersionValue = "28.2.13676358"
val skipRustBuild = (project.findProperty("skipRustBuild") as String?)?.toBoolean() ?: false

android {
    namespace = "app.aerimusic.aeri"
    compileSdk = 37
    ndkVersion = ndkVersionValue

    defaultConfig {
        applicationId = "app.aerimusic.aeri"
        minSdk = 34
        targetSdk = 37
        versionCode = 1
        versionName = "0.5.1"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

val copyLibCppShared = tasks.register<Copy>("copyLibCppShared") {
    val sdkDir = System.getenv("ANDROID_HOME") ?: "/opt/android-sdk"
    val ndkDir = System.getenv("ANDROID_NDK_HOME") ?: "$sdkDir/ndk/$ndkVersionValue"
    from("$ndkDir/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so")
    into(layout.projectDirectory.dir("src/main/jniLibs/arm64-v8a"))
}

val buildRustAndroidDebug = tasks.register<Exec>("buildRustAndroidDebug") {
    workingDir = project.rootDir.parentFile
    val sdkDir = System.getenv("ANDROID_HOME") ?: "/opt/android-sdk"
    val ndkDir = System.getenv("ANDROID_NDK_HOME") ?: "$sdkDir/ndk/$ndkVersionValue"
    environment("ANDROID_HOME", sdkDir)
    environment("ANDROID_NDK_HOME", ndkDir)
    environment(
        "BINDGEN_EXTRA_CLANG_ARGS_aarch64_linux_android",
        "--sysroot=$ndkDir/toolchains/llvm/prebuilt/linux-x86_64/sysroot",
    )
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "--platform", "34",
        "-o", File(project.projectDir, "src/main/jniLibs").absolutePath,
        "build", "--lib",
    )
    onlyIf { !skipRustBuild }
    dependsOn(copyLibCppShared)
}

tasks.named("preBuild") {
    dependsOn(copyLibCppShared)
    if (!skipRustBuild) {
        dependsOn(buildRustAndroidDebug)
    }
}

dependencies {
    implementation("androidx.games:games-activity:4.4.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.12.4")
    implementation("androidx.media:media:1.7.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
}
