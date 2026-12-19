plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release credentials are supplied only through the CI environment.
// Never commit a keystore, passwords, or signing properties to the repository.
val releaseStoreFilePath = System.getenv("MATHEUS_RELEASE_STORE_FILE")
val releaseStorePasswordValue = System.getenv("MATHEUS_RELEASE_STORE_PASSWORD")
val releaseKeyAliasValue = System.getenv("MATHEUS_RELEASE_KEY_ALIAS")
val releaseKeyPasswordValue = System.getenv("MATHEUS_RELEASE_KEY_PASSWORD")
val releaseSigningConfigured = listOf(
    releaseStoreFilePath,
    releaseStorePasswordValue,
    releaseKeyAliasValue,
    releaseKeyPasswordValue
).all { !it.isNullOrBlank() }

android {
    namespace = "com.matheus.app"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.matheus.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake { cppFlags += listOf("-std=c++17") }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = file(requireNotNull(releaseStoreFilePath))
                storePassword = requireNotNull(releaseStorePasswordValue)
                keyAlias = requireNotNull(releaseKeyAliasValue)
                keyPassword = requireNotNull(releaseKeyPasswordValue)
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    // Google-maintained smali/baksmali (BSD-3-Clause): real DEX parsing and disassembly.
    implementation("com.android.tools.smali:smali-baksmali:3.0.10")
    implementation("org.tukaani:xz:1.9")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Real SSH client for the optional per-agent remote computer (mwiede JSch fork, BSD).
    implementation("com.github.mwiede:jsch:0.2.21")
    // On-device OCR for screenshots sent to Matheux (no cloud upload).
    implementation("com.google.mlkit:text-recognition:16.0.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

// The pinned official Frida Gadget binaries are fetched (SHA-256 verified
// against gadget-manifest.json) before any build/test, so the repository
// itself only carries text: config, java-bridge script and this fetcher.
val fetchFridaGadget = tasks.register<Exec>("fetchFridaGadget") {
    workingDir = rootProject.projectDir
    commandLine("python3", "tools/fetch_frida_gadget.py")
    inputs.file(rootProject.file("app/src/main/assets/frida/gadget-manifest.json"))
    inputs.file(rootProject.file("tools/fetch_frida_gadget.py"))
    outputs.files(
        listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64").map {
            file("src/main/jniLibs/$it/libfrida-gadget.so")
        }
    )
}
tasks.named("preBuild") { dependsOn(fetchFridaGadget) }
