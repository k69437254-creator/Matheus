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

    defaultConfig {
        applicationId = "com.matheus.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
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
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
