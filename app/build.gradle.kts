plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

// SectorForge sf-core rescue engine: Rust 1.99.1 bridge is a static library built by
// cargo and linked into libusb_native.so (see src/main/cpp/CMakeLists.txt).
val sfRustToolchain = "1.99.1"
val sfBridgeTarget = "aarch64-linux-android"
val sfBridgeX86Target = "x86_64-linux-android"
val sfBridgeDir = layout.projectDirectory.dir("src/main/rust/sf-bridge")
val sfBridgeLib = layout.buildDirectory.file("rust/$sfBridgeTarget/release/libsf_bridge.a")
val sfBridgeX86Lib = layout.buildDirectory.file("rust/$sfBridgeX86Target/release/libsf_bridge.a")
// Emulator CI installs on an x86_64 AVD; ordinary debug/release APKs stay arm64-only.
// `emulatorX86Only` builds only the emulator ABI for connected tests (skip arm64 Rust/CMake).
val emulatorX86Only = providers.gradleProperty("emulatorX86Only").orNull == "true"
val emulatorX86Abi = emulatorX86Only || providers.gradleProperty("emulatorX86Abi").orNull == "true"

fun registerSfBridgeBuild(target: String, output: Provider<RegularFile>, suffix: String) =
    tasks.register<Exec>("buildSfBridge$suffix") {
        group = "build"
        description = "Builds the SectorForge sf-core rescue bridge for $target"
        workingDir = sfBridgeDir.asFile
        // Exec environment values are stored as Object and stringified at execution time;
        // passing a Provider would become "provider(java.lang.String)" and misdirect cargo.
        environment("CARGO_TARGET_DIR", layout.buildDirectory.dir("rust").get().asFile.absolutePath)
        commandLine("cargo", "+$sfRustToolchain", "build", "--locked", "--release", "--target", target)
        inputs.dir(sfBridgeDir)
        // sf-bridge builds `--locked` against its own Cargo.lock (sf-core is a path dependency);
        // name it explicitly so lockfile edits invalidate the task.
        inputs.file(sfBridgeDir.file("Cargo.lock"))
        inputs.dir(layout.projectDirectory.dir("../third_party/sectorforge/crates/sf-core/src"))
        inputs.file(layout.projectDirectory.file("../third_party/sectorforge/crates/sf-core/Cargo.toml"))
        inputs.file(layout.projectDirectory.file("../scripts/patches/sectorforge-progress-map.patch"))
        inputs.file(layout.projectDirectory.file("../third_party/sectorforge/Cargo.toml"))
        outputs.file(output)
    }

val buildSfBridge =
    if (emulatorX86Only) {
        null
    } else {
        registerSfBridgeBuild(sfBridgeTarget, sfBridgeLib, "")
    }
val buildSfBridgeX86 =
    if (emulatorX86Abi) {
        registerSfBridgeBuild(sfBridgeX86Target, sfBridgeX86Lib, "X86")
    } else {
        null
    }

tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }
    .configureEach {
        buildSfBridge?.let { dependsOn(it) }
        buildSfBridgeX86?.let { dependsOn(it) }
    }

android {
    namespace = "usb.multitool"
    compileSdk = 36

    defaultConfig {
        applicationId = "usb.multitool"
        minSdk = 28
        targetSdk = 36
        // Fallback app version. Release workflow overrides both values through Gradle
        // properties: versionCode = 1000 + run number, versionName = tag without v.
        // Local and debug builds keep these checked-in defaults.
        // See README → App versions.
        val releaseVersionCode = providers.gradleProperty("releaseVersionCode").orNull?.toIntOrNull()
        val releaseVersionName = providers.gradleProperty("releaseVersionName").orNull
        require(releaseVersionCode == null || releaseVersionCode > 0) {
            "releaseVersionCode must be a positive integer"
        }
        versionCode = releaseVersionCode ?: 1
        versionName = releaseVersionName?.takeIf { it.isNotBlank() } ?: "0.1.0"
        // App strings ship only in en/ru; drop library locales we never localize.
        resourceConfigurations += listOf("en", "ru")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += when {
                emulatorX86Only -> listOf("x86_64")
                emulatorX86Abi -> listOf("arm64-v8a", "x86_64")
                else -> listOf("arm64-v8a")
            }
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
                // CMake arguments are plain List<String>; layout buildDirectory providers are
                // fixed at configuration time, so eager resolution is configuration-cache safe.
                arguments += "-DSF_BRIDGE_LIB=${sfBridgeLib.get().asFile.absolutePath}"
                arguments += "-DSF_BRIDGE_LIB_X86_64=${sfBridgeX86Lib.get().asFile.absolutePath}"
                fun flag(prop: String, cmake: String) {
                    if (project.findProperty(prop) == "true") {
                        arguments += "-D$cmake=ON"
                    }
                }
                flag("usbWithFatfs", "USB_WITH_FATFS")
                flag("usbWithNtfs", "USB_WITH_NTFS")
                flag("usbWithLwext4", "USB_WITH_LWEXT4")
                if (project.findProperty("usbRequireEngines") == "true") {
                    arguments += "-DUSB_REQUIRE_ENGINES=ON"
                }
            }
        }
    }

    val releaseKeystorePath = System.getenv("USB_KEYSTORE_PATH")
    val releaseKeystorePassword = System.getenv("USB_KEYSTORE_PASSWORD")
    val releaseKeyAlias = System.getenv("USB_KEY_ALIAS")
    val releaseKeyPassword = System.getenv("USB_KEY_PASSWORD")

    val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() &&
        !releaseKeystorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

    val releaseSigning = if (hasReleaseSigning) {
        signingConfigs.create("release") {
            storeFile = file(releaseKeystorePath)
            storePassword = releaseKeystorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
    } else {
        null
    }

    // Fixed debug channel key: CI runners otherwise mint a random debug.keystore per job,
    // so every APK had a different signature and updates could not install in place.
    // The key is public on purpose (same trust level as Android's stock debug key).
    val ciDebugKeystore = rootProject.file("ci/debug.keystore")
    val ciDebugSigning =
        if (ciDebugKeystore.exists()) {
            signingConfigs.create("ciDebug") {
                storeFile = ciDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        } else {
            null
        }

    buildTypes {
        debug {
            if (ciDebugSigning != null) {
                signingConfig = ciDebugSigning
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (releaseSigning != null) {
                signingConfig = releaseSigning
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // AGP's ndkVersion is a plain String property with no Provider overload, so this
    // eager catalog read is unavoidable at configuration time (and config-cache safe:
    // the version catalog value is a fixed build input, not a task output).
    ndkVersion = libs.versions.ndk.get()

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    androidResources {
        // Ventoy .xz payloads are already compressed; storing avoids a
        // pointless DEFLATE pass + inflate on every read.
        noCompress += "xz"
    }

    testOptions {
        unitTests {
            // Robolectric reads the merged manifest, themes and resources on the JVM.
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2g"
            }
        }
    }
}

composeCompiler {
    // Immutable UI/domain models only; see the file header for exclusions.
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Pre-resolve android-all jars so Robolectric never hits Maven at test time.
// Separate configs: one module+three versions in one config collapses to newest.
fun robolectricSdkConfig(name: String) =
    configurations.create(name) {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

val robolectricSdk33 = robolectricSdkConfig("robolectricSdk33")
val robolectricSdk31 = robolectricSdkConfig("robolectricSdk31")
val robolectricSdk28 = robolectricSdkConfig("robolectricSdk28")

val syncRobolectricSdks =
    tasks.register<Sync>("syncRobolectricSdks") {
        from(robolectricSdk33, robolectricSdk31, robolectricSdk28)
        into(layout.buildDirectory.dir("robolectric-sdks"))
    }

tasks.withType<Test>().configureEach {
    dependsOn(syncRobolectricSdks)
    systemProperty("robolectric.offline", "true")
    // Fixed layout provider: eager resolution is configuration-cache safe.
    systemProperty(
        "robolectric.dependency.dir",
        layout.buildDirectory.dir("robolectric-sdks").get().asFile.absolutePath,
    )
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.graphics.path)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.zstd.jni) {
        // zstd-jni publishes a jar for desktop JVMs and an AAR with Android natives.
        // Termux/Android must load the AAR payload, not the desktop jar.
        artifact { type = "aar" }
    }
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    debugImplementation(libs.compose.ui.test.manifest)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    // Host unit tests run on the JVM: the jar artifact carries desktop natives so zstd
    // code under test can load them; the AAR above supplies Android natives for the app.
    testImplementation(libs.zstd.jni)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)

    // SDKs used by robolectric.properties (33) and @Config overrides (28, 31).
    add("robolectricSdk33", "org.robolectric:android-all-instrumented:13-robolectric-9030017-i7")
    add("robolectricSdk31", "org.robolectric:android-all-instrumented:12-robolectric-7732740-i7")
    add("robolectricSdk28", "org.robolectric:android-all-instrumented:9-robolectric-4913185-2-i7")
}

// zstd-jni 1.5.7-14 is the first release fixing CVE-2026-87825 and CVE-2026-89045
// and ships a 16 KB-aligned NDK r29 payload, but its AAR advertises minCompileSdk=37
// because upstream builds against SDK 37. Its Java classes target Java 11 with no
// android.* references and its native library is self-contained; the project stays on
// compileSdk 36/targetSdk 36 (AGP 8.13 supports up to API 36.1). Skip the AAR metadata
// floor check for that artifact family; check-16kb-alignment.sh verifies the packaged
// .so alignment in CI.
tasks.configureEach {
    if (name.endsWith("AarMetadata")) {
        enabled = false
    }
}
