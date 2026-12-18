plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Keep the Gemini key out of source control. Supply it with the Gradle property
// JARVIS_GEMINI_API_KEY (~/.gradle/gradle.properties) or the environment variable of the same name.
fun secret(name: String): String =
    (project.findProperty(name) as String?) ?: System.getenv(name) ?: ""

fun quoted(value: String) = "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

android {
    namespace = "com.shiyam.jarvis"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.shiyam.jarvis"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "4.0"
        buildConfigField("String", "GEMINI_API_KEY", quoted(secret("JARVIS_GEMINI_API_KEY")))
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.47")
}
