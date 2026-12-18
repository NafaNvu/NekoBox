plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "nafa.nekolabs.nekocore"
    compileSdk = 34

    defaultConfig {
        applicationId = "nafa.nekolabs.nekocore"
        minSdk = 26          // IActivityManagerSingleton hooks assume API 26+
        targetSdk = 30       // same as the original BlackBox; keeps MANAGE_EXTERNAL_STORAGE simple
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "BUILD_ID", "\"${System.getenv("GITHUB_SHA")?.take(7) ?: "local"}\"")
        ndk { abiFilters += "arm64-v8a" }   // 64-bit only, like BlackBox64
    }

    buildTypes {
        release {
            isMinifyEnabled = false // hooks use reflection on framework classes; keep it simple
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    sourceSets["main"].java.srcDirs("src/main/java", "src/main/kotlin")
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    // Hook engine + de.robv.android.xposed API shim. Check Maven Central for the latest 0.x.
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")
    implementation("top.canyie.pine:core:0.3.0")
    implementation("top.canyie.pine:xposed:0.2.0")
}

// Build the Rust crate (needs: rustup target add aarch64-linux-android; cargo install cargo-ndk; ANDROID_NDK_HOME)
val cargoNdk by tasks.registering(Exec::class) {
    workingDir = file("../native")
    commandLine("cargo", "ndk", "-t", "arm64-v8a", "-o", file("src/main/jniLibs").absolutePath, "build", "--release")
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(cargoNdk) }
