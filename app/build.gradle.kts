import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services") // читає app/google-services.json
}

// адреса сервера — local.properties (dtek.server=https://...), у репозиторій не потрапляє
val server: String = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}.getProperty("dtek.server") ?: "https://dtek.example.com"

android {
    namespace = "dtek.schedule"
    compileSdk = 34
    defaultConfig {
        applicationId = "dp.dtek.schedule" // так застосунок зареєстровано у Firebase
        minSdk = 26
        targetSdk = 34
        versionCode = 9 // збільшувати з кожним випуском: за ним застосунок бачить оновлення (Updater)
        versionName = "1.8"
        buildConfigField("String", "SERVER", "\"$server\"") // HTTPS: Caddy → dtek_server
    }
    buildFeatures { buildConfig = true }
    // Ключ застосунку: keystore.properties + keystore/dtek-release.jks (не втрачати — оновлення підписуються лише ним).
    // Підписи v1+v2+v3: установник MIUI відмовляє («Приложение не установлено») APK лише з v2.
    val keyProps = Properties().apply {
        rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    signingConfigs {
        create("release") {
            storeFile = keyProps.getProperty("storeFile")?.let { rootProject.file(it) }
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // в android.jar org.json — лише заглушки
}
