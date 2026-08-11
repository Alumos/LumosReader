import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
}

android {
    namespace = "xyz.alumos.lumosreader.reader.nativeview"
    compileSdk = 36
    defaultConfig {
        minSdk = 23
        testInstrumentationRunner = "xyz.alumos.lumosreader.reader.nativeview.NativeTextPageViewInstrumentation"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
