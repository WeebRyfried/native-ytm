import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val ndk = "30.0.16248370"

/**
 * The version, the desktop's: one number for both, from its Cargo.toml. The
 * engine's own (core/Cargo.toml, which its updater goes by) must say the same.
 * Android's version code from it: 0.5.5 is 505, 1.2.3 is 10203.
 */
fun cargoVersion(file: File) = Regex("""(?m)^version\s*=\s*"([^"]+)"""").find(file.readText())?.groupValues?.get(1)
    ?: error("No version in $file")
val appVersion = cargoVersion(rootProject.file("../Cargo.toml")).also { desktop ->
    val engine = cargoVersion(rootProject.file("core/Cargo.toml"))
    check(engine == desktop) { "core/Cargo.toml is at $engine, the desktop's Cargo.toml at $desktop: give them the same version" }
}
val appVersionCode = appVersion.split(".").map(String::toInt).let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

/** Phones, and the emulator. `-Pabis=arm64-v8a` builds for one alone. */
val targets = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
    .filterKeys { abi -> (findProperty("abis") as String?)?.split(",")?.contains(abi) ?: true }

android {
    namespace = "com.nativeytm"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = ndk

    defaultConfig {
        applicationId = "com.nativeytm.android"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
    }

    splits {
        abi {
            isEnable = true
            reset()
            include(*targets.keys.toTypedArray())
            isUniversalApk = false
        }
    }

    signingConfigs {
        // The key and its passwords stay out of the repository: see README.
        val file = rootProject.file("keystore/release.properties")
        if (file.isFile) {
            val key = Properties().apply { file.inputStream().use(::load) }
            create("release") {
                storeFile = rootProject.file("keystore/" + key.getProperty("store"))
                storePassword = key.getProperty("storePassword")
                keyAlias = key.getProperty("alias")
                keyPassword = key.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/AL2.0", "META-INF/LGPL2.1")
        // The app runs Python and QuickJS as programs, which Android allows
        // only for files it unpacked from the package itself.
        jniLibs.useLegacyPackaging = true
        jniLibs.keepDebugSymbols += setOf("**/libpython*.so", "**/libqjs.so")
    }

    androidResources {
        noCompress += listOf("zip")
    }
}

kotlin {
    jvmToolchain(21)
}

// The whole app on this PC (app/src/test): the engine compiled for it, and
// Android stood in for by Robolectric. `cargo build --release --lib` in
// core/ first.
android.testOptions.unitTests.isIncludeAndroidResources = true
tasks.withType<Test>().configureEach {
    systemProperty("java.library.path", rootProject.file("core/target/release").path)
    systemProperty("robolectric.graphicsMode", "NATIVE")
    systemProperty("robolectric.pixelCopyRenderMode", "hardware")
    System.getProperties().filterKeys { it.toString().startsWith("ytm.") }.forEach { (k, v) -> systemProperty(k.toString(), v) }
    // `-Dytm.env.NAME=value`: the engine's own test switches (NATIVE_YTM_RELAY…).
    System.getProperties().filterKeys { it.toString().startsWith("ytm.env.") }.forEach { (k, v) -> environment(k.toString().removePrefix("ytm.env."), v) }
    maxHeapSize = "3g"
    testLogging.showStandardStreams = true
    outputs.upToDateWhen { false }
}

// ---- The engine (core/), compiled by cargo for each kind of phone ------------

val sdk: String = Properties().run {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load)
    getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME") ?: error("No Android SDK: set sdk.dir in local.properties")
}
val windows = System.getProperty("os.name").startsWith("Windows")
val engineOut = layout.buildDirectory.dir("engine/jniLibs")

val engine = targets.map { (abi, triple) ->
    tasks.register<Exec>("engine-$abi") {
        group = "build"
        description = "Compiles the engine for $abi"
        val core = rootProject.file("core")
        val host = if (windows) "windows-x86_64" else if (System.getProperty("os.name").startsWith("Mac")) "darwin-x86_64" else "linux-x86_64"
        val bin = "$sdk/ndk/$ndk/toolchains/llvm/prebuilt/$host/bin"
        val clang = "$bin/$triple${android.defaultConfig.minSdk}-clang" + if (windows) ".cmd" else ""
        val name = triple.replace('-', '_')
        workingDir = core
        environment("CC_$name", clang)
        environment("AR_$name", "$bin/llvm-ar" + if (windows) ".exe" else "")
        environment("CARGO_TARGET_${name.uppercase()}_LINKER", clang)
        // Android 15 and later may use 16 KB pages.
        environment("CARGO_TARGET_${name.uppercase()}_RUSTFLAGS", "-Clink-arg=-Wl,-z,max-page-size=16384")
        commandLine("cargo", "build", "--release", "--lib", "--target", triple)
        inputs.dir("$core/src")
        inputs.dir("$core/assets")
        inputs.files("$core/Cargo.toml", "$core/Cargo.lock", rootProject.file("../CHANGELOG.md"))
        val built = File(core, "target/$triple/release/libnativeytm.so")
        val placed = engineOut.get().file("$abi/libnativeytm.so").asFile
        outputs.file(placed)
        doLast {
            placed.parentFile.mkdirs()
            built.copyTo(placed, overwrite = true)
        }
    }
}

android.sourceSets.getByName("main").jniLibs.directories.add(engineOut.get().asFile.path)
// `-PskipEngine` takes it as last compiled, for work on the interface alone.
if (!hasProperty("skipEngine")) tasks.named("preBuild") { dependsOn(engine) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
    implementation("io.coil-kt.coil3:coil-svg:3.6.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core-ktx:1.7.0")
}
