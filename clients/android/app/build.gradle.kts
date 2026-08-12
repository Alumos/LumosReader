import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val repositoryVersion = rootProject.file("../../internal/version/VERSION").readText().trim()

android {
    namespace = "xyz.alumos.lumosreader"
    compileSdk = 36

    defaultConfig {
        applicationId = "xyz.alumos.lumosreader"
        minSdk = 23
        targetSdk = 36
        versionCode = providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 1
        // Release builds may override this with -PversionName; local builds use the repository source.
        versionName = providers.gradleProperty("versionName").orNull ?: repositoryVersion
    }

    signingConfigs {
        create("release") {
            val store = providers.environmentVariable("ANDROID_KEYSTORE_FILE").orNull
            if (store != null) {
                storeFile = file(store)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (providers.environmentVariable("ANDROID_KEYSTORE_FILE").isPresent) signingConfig = signingConfigs.getByName("release")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    lint { abortOnError = true }
    packaging { jniLibs.useLegacyPackaging = true }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":reader-native"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    testImplementation("junit:junit:4.13.2")
}

// Wire the application lifecycle directly to the Rust task as well as the
// core library lifecycle. This remains correct if AGP changes project
// dependency task inference in a future version.
tasks.matching { it.name == "preBuild" || it.name.endsWith("PreBuild") }.configureEach {
    dependsOn(":core:buildRustCore")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
