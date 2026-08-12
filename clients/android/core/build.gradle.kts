import com.android.build.gradle.tasks.ExtractAnnotations
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
}

val rustDirectory = rootProject.layout.projectDirectory.dir("rust")
val rustJniLibs = layout.projectDirectory.dir("src/main/jniLibs")
val rustOutputs = listOf(
    rustJniLibs.file("arm64-v8a/liblumos_core.so").asFile,
    rustJniLibs.file("armeabi-v7a/liblumos_core.so").asFile,
)
val generatedBindings = layout.buildDirectory.dir("generated/uniffi")
val rustNdkVersion = "28.2.13676358"

android {
    namespace = "xyz.alumos.lumosreader.core"
    compileSdk = 36
    ndkVersion = rustNdkVersion
    defaultConfig { minSdk = 23 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets {
        named("main") {
            kotlin.directories.add(generatedBindings.get().asFile.absolutePath)
        }
    }
    lint {
        // UniFFI's generated compatibility helper probes java.lang.ref.Cleaner at
        // runtime and safely falls back on Android versions below API 33.
        disable += "NewApi"
    }
}

val buildRustCore = tasks.register<Exec>("buildRustCore") {
    description = "Build the Rust core for every Android ABI packaged by the app."
    group = "build"
    inputs.files(fileTree(rustDirectory) {
        include("Cargo.toml", "Cargo.lock", "build.rs", "uniffi.toml", "src/**")
    })
    outputs.files(rustOutputs)
    workingDir(rustDirectory)
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "-t", "armeabi-v7a",
        "-o", rustJniLibs.asFile.absolutePath,
        "build", "--release", "--lib",
    )
    // cargo-ndk does not read local.properties. Pass the SDK's selected NDK
    // through explicitly so Android Studio and command-line builds use the
    // same toolchain. Existing ANDROID_NDK_HOME remains authoritative.
    val configuredNdk = providers.environmentVariable("ANDROID_NDK_HOME")
        .orElse(providers.environmentVariable("ANDROID_NDK_ROOT"))
        .orNull
    if (configuredNdk == null) {
        val sdkDir = providers.environmentVariable("ANDROID_SDK_ROOT").orNull
            ?: providers.environmentVariable("ANDROID_HOME").orNull
            ?: rootProject.file("local.properties").takeIf { it.isFile }
                ?.readLines()
                ?.firstOrNull { it.trimStart().startsWith("sdk.dir=") }
                ?.substringAfter('=')
                ?.replace("\\:", ":")
                ?.replace("\\\\", "\\")
        sdkDir?.let { environment("ANDROID_NDK_HOME", file(it).resolve("ndk/$rustNdkVersion").absolutePath) }
    }
    doLast {
        rustOutputs.forEach { output ->
            check(output.isFile && output.length() > 0L) {
                "Rust core build did not produce ${output.absolutePath}"
            }
        }
    }
}

val generateUniFfiBindings = tasks.register<Exec>("generateUniFfiBindings") {
    inputs.files(
        rustDirectory.file("src/lumos_core.udl"),
        rustDirectory.file("src/lib.rs"),
        rustDirectory.file("uniffi.toml"),
    )
    outputs.dir(generatedBindings)
    workingDir(rustDirectory)
    commandLine(
        "cargo", "run", "--quiet", "--bin", "uniffi-bindgen", "--",
        "generate", "src/lumos_core.udl", "--language", "kotlin",
        "--config", "uniffi.toml", "--out-dir", generatedBindings.get().asFile.absolutePath,
    )
}

// Keep native compilation ahead of binding generation and every Android
// variant. This makes :app:assembleDebug/Release self-contained instead of
// relying on a CI-only pre-step that can leave a missing core .so behind.
generateUniFfiBindings.configure { dependsOn(buildRustCore) }
tasks.matching { it.name == "preBuild" || it.name.endsWith("PreBuild") }.configureEach {
    dependsOn(buildRustCore)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(generateUniFfiBindings)
}

tasks.withType<ExtractAnnotations>().configureEach {
    dependsOn(generateUniFfiBindings)
}

dependencies {
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
