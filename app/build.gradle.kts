import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.ioniq5.bluelink"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "app.ionlink"
        minSdk = 31
        targetSdk = 35
        versionCode = 15
        versionName = "1.8"
    }
    // signed with the car apps' own key when it's on this machine (~/projects/keys, backed up in the phone's
    // Documents), so an update always installs over the last one; anyone else builds with the usual debug key
    val keyProps = file("/root/projects/keys/keystore.properties")
    if (keyProps.exists()) {
        signingConfigs {
            create("car") {
                val k = Properties().apply { keyProps.inputStream().use { s -> load(s) } }
                storeFile = file(k.getProperty("storeFile")); storePassword = k.getProperty("storePassword")
                keyAlias = k.getProperty("keyAlias"); keyPassword = k.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        val car = signingConfigs.findByName("car")
        debug { if (car != null) signingConfig = car }
        release { isMinifyEnabled = false; signingConfig = car ?: signingConfigs.getByName("debug") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // the real one: Android's is only stubs in tests
}
