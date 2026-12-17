plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")
// Release signing. Use the SAME keystore for every build you hand out, otherwise Android refuses to
// install an update over the old app. Values come from env vars (GitHub Actions) or gradle properties.
fun prop(k: String): String? = System.getenv(k) ?: (project.findProperty(k) as String?)
val ksFile = prop("KEYSTORE_FILE")

android {
    namespace = "com.zentro.duoturbo"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.zentro.duoturbo"
        minSdk = 26
        targetSdk = 34
        // CI passes -PversionCode=<n> -PversionName=<x.y.z>. versionCode MUST grow with every release.
        versionCode = prop("versionCode")?.toIntOrNull() ?: 3
        versionName = prop("versionName") ?: "1.3"
        // Where the in-app updater looks for new versions (GitHub Releases API or a raw version.json).
        val updateUrl = prop("updateUrl") ?: "https://api.github.com/repos/YOUR_GITHUB_USER/ZentroDuoTurbo/releases/latest"
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
    }
    signingConfigs {
        if (ksFile != null && file(ksFile).exists()) create("release") {
            storeFile = file(ksFile)
            storePassword = prop("KEYSTORE_PASSWORD")
            keyAlias = prop("KEY_ALIAS")
            keyPassword = prop("KEY_PASSWORD")
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfigs.findByName("release")?.let { signingConfig = it } }
        // Debug builds also use the shared keystore when present, so debug APKs from CI update over each other too.
        debug { signingConfigs.findByName("release")?.let { signingConfig = it } }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    // Appwrite (OkHttp/Gson) and Firebase/ML Kit ship overlapping licence files; keep the first copy.
    packaging { resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/LICENSE*", "META-INF/NOTICE*") } }
}
dependencies {
    // Cloud backends: Firebase (BOM keeps its artifacts in lock-step) and Appwrite, selectable at runtime
    implementation(platform("com.google.firebase:firebase-bom:33.4.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-database")
    implementation("com.google.firebase:firebase-storage")
    implementation("com.google.firebase:firebase-messaging")
    implementation("io.appwrite:sdk-for-android:6.1.0")
    // On-device English -> Hindi chat translation
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    val bom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    // WebRTC voice calls (package org.webrtc)
    implementation("io.getstream:stream-webrtc-android:1.1.1")
}
