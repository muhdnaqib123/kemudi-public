import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "my.kemudi"
    compileSdk = 34

    // Real release key. Test APKs stay on the debug key on purpose: a debug-signed
    // build must never reach the website, or updates break for everyone who installed it.
    val ksProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        create("kemudiRelease") {
            if (ksProps.getProperty("storeFile") != null) {
                storeFile = file(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "my.kemudi"
        minSdk = 29
        targetSdk = 34
        versionCode = 40
        versionName = "0.12.3"
    }

    buildTypes {
        debug {
            // Ship the obfuscated build even in test APKs, so what he installs matches release.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (ksProps.getProperty("storeFile") != null)
                signingConfigs.getByName("kemudiRelease") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("com.google.zxing:core:3.5.3") // draws the DuitNow QR
    testImplementation("junit:junit:4.13.2")
}
