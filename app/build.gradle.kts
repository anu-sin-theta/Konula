import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.redrive"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.redrive"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // GitHub App client ID for Device Flow; set `github.clientId=...` in local.properties.
        buildConfigField("String", "GITHUB_CLIENT_ID", "\"${localProps.getProperty("github.clientId", "")}\"")
        // Slug of that GitHub App (github.com/apps/<slug>), used for the "choose a repository" shortcut.
        buildConfigField("String", "GITHUB_APP_SLUG", "\"${localProps.getProperty("github.appSlug", "")}\"")
        // Telegram API credentials (https://my.telegram.org): telegram.apiId / telegram.apiHash in local.properties.
        buildConfigField("int", "TELEGRAM_API_ID", (localProps.getProperty("telegram.apiId", "0").toIntOrNull() ?: 0).toString())
        buildConfigField("String", "TELEGRAM_API_HASH", "\"${localProps.getProperty("telegram.apiHash", "")}\"")
        // Keep the APK light: ship a single ABI (TDLib's native lib is the big cost later).
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release {
            // Personal sideload: sign with the debug key so the optimized build installs over the debug one.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    // AGP 8.7's lint crashes on Kotlin 2.4 metadata; skip the release-time lint pass (it never blocks real errors: the compiler does).
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    // R8 keeps only the icons actually used in release builds.
    implementation(libs.compose.icons)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime)
    // On-device EmbeddingGemma 2 for smart (semantic) photo search.
    implementation(libs.litertlm)
    // Same LiteRT runtime LiteRT-LM already ships; declared so the face model can use its Interpreter API.
    implementation(libs.litert)
    // On-device OCR (Latin + Devanagari) and face detection; models come from Google Play services.
    implementation(libs.mlkit.text)
    implementation(libs.mlkit.text.devanagari)
    implementation(libs.mlkit.face)
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
