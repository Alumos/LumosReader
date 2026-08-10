import com.android.build.gradle.tasks.ExtractAnnotations
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
}

val rustDirectory = rootProject.layout.projectDirectory.dir("rust")
val generatedBindings = layout.buildDirectory.dir("generated/uniffi")

android {
    namespace = "xyz.alumos.lumosreader.core"
    compileSdk = 36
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
