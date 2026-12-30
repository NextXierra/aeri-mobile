import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
}

val ndkVersionValue = "28.2.13676358"
val skipRustBuild = (project.findProperty("skipRustBuild") as String?)?.toBoolean() ?: false

val allAbiTriples = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "armeabi-v7a" to "arm-linux-androideabi",
    "x86_64" to "x86_64-linux-android",
)
val requestedAbis = (project.findProperty("abis") as String?)
    ?.split(",")
    ?.map { it.trim() }
    ?.filter { it in allAbiTriples }
    ?.takeIf { it.isNotEmpty() }
    ?: allAbiTriples.keys.toList()
val buildUniversal = (project.findProperty("universal") as String?)?.toBoolean()
    ?: (requestedAbis.size > 1)

val keystoreProperties = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) {
        f.inputStream().use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String? =
    keystoreProperties.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }

val releaseStorePath = signingProp("storeFile", "AERI_KEYSTORE_PATH")
val releaseStorePassword = signingProp("storePassword", "AERI_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp("keyAlias", "AERI_KEY_ALIAS")
val releaseKeyPassword = signingProp("keyPassword", "AERI_KEY_PASSWORD")
val hasReleaseSigning = releaseStorePath != null &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null &&
    rootProject.file(releaseStorePath).isFile

android {
    namespace = "app.aerimusic.aeri"
    compileSdk = 37
    ndkVersion = ndkVersionValue

    defaultConfig {
        applicationId = "app.aerimusic.aeri"
        minSdk = 34
        targetSdk = 37
        versionCode = 4
        versionName = "0.5.1-mobile.4"
    }

    splits {
        abi {
            isEnable = true
            reset()
            include(*requestedAbis.toTypedArray())
            isUniversalApk = buildUniversal
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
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
        }
    }
}

val sdkDir = System.getenv("ANDROID_HOME") ?: "/opt/android-sdk"
val ndkDir = System.getenv("ANDROID_NDK_HOME") ?: "$sdkDir/ndk/$ndkVersionValue"
val ndkSysroot = "$ndkDir/toolchains/llvm/prebuilt/linux-x86_64/sysroot"

val abiTriples = allAbiTriples.filterKeys { it in requestedAbis }

val copyLibCppTasks = abiTriples.map { (abi, triple) ->
    val suffix = abi.replace("-", "").replaceFirstChar { it.uppercase() }
    tasks.register<Copy>("copyLibCppShared$suffix") {
        from("$ndkSysroot/usr/lib/$triple/libc++_shared.so")
        into(layout.projectDirectory.dir("src/main/jniLibs/$abi"))
    }
}

val copyLibCppShared = tasks.register("copyLibCppShared") {
    dependsOn(copyLibCppTasks)
}

fun registerRustBuildTask(name: String, release: Boolean) = tasks.register<Exec>(name) {
    workingDir = project.rootDir.parentFile
    environment("ANDROID_HOME", sdkDir)
    environment("ANDROID_NDK_HOME", ndkDir)
    environment("BINDGEN_EXTRA_CLANG_ARGS_aarch64_linux_android", "--sysroot=$ndkSysroot")
    environment("BINDGEN_EXTRA_CLANG_ARGS_armv7_linux_androideabi", "--sysroot=$ndkSysroot")
    environment("BINDGEN_EXTRA_CLANG_ARGS_x86_64_linux_android", "--sysroot=$ndkSysroot")
    val cmd = mutableListOf("cargo", "ndk")
    for (abi in requestedAbis) {
        cmd += "-t"
        cmd += abi
    }
    cmd += listOf(
        "--platform", "34",
        "-o", File(project.projectDir, "src/main/jniLibs").absolutePath,
        "build", "--lib",
    )
    if (release) {
        cmd += "--release"
    }
    commandLine(cmd)
    onlyIf { !skipRustBuild }
    dependsOn(copyLibCppShared)
}

val buildRustAndroidDebug = registerRustBuildTask("buildRustAndroidDebug", release = false)
val buildRustAndroidRelease = registerRustBuildTask("buildRustAndroidRelease", release = true)

tasks.named("preBuild") {
    dependsOn(copyLibCppShared)
}

if (!skipRustBuild) {
    tasks.configureEach {
        if (name == "preDebugBuild") {
            dependsOn(buildRustAndroidDebug)
        } else if (name == "preReleaseBuild") {
            dependsOn(buildRustAndroidRelease)
        }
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
