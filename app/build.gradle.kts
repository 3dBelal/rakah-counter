import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing key lives outside the repo; its settings are in keystore.properties (not on GitHub).
val keyProps = Properties()
val keyFile = rootProject.file("keystore.properties")
if (keyFile.exists()) keyFile.inputStream().use { stream -> keyProps.load(stream) }

android {
    namespace = "com.rakah.counter"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rakah.counter"
        minSdk = 24
        targetSdk = 35
        versionCode = 3
        versionName = "0.3"
    }

    signingConfigs {
        val ks = keyProps["storeFile"] as String?
        if (ks != null) create("release") {
            storeFile = file(ks)
            storePassword = keyProps["storePassword"] as String
            keyAlias = keyProps["keyAlias"] as String
            keyPassword = keyProps["keyPassword"] as String
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    // Bundled model: runs fully on the phone, no download, no internet.
    implementation("com.google.mlkit:face-detection:16.1.7")
}
