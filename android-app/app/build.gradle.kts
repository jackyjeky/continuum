plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.continuum.android"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.continuum.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Deterministic signing: CI may override with repository secrets
    // (CONTINUUM_KEYSTORE_FILE / _PASSWORD / _KEY_ALIAS / _KEY_PASSWORD); otherwise the committed
    // open-source keystore is used so every release/build shares one stable signature.
    signingConfigs {
        create("continuum") {
            val envFile = System.getenv("CONTINUUM_KEYSTORE_FILE")
            storeFile = if (!envFile.isNullOrBlank()) file(envFile)
            else rootProject.file("keystore/continuum-opensource.jks")
            storePassword = System.getenv("CONTINUUM_KEYSTORE_PASSWORD") ?: "continuum-opensource"
            keyAlias = System.getenv("CONTINUUM_KEY_ALIAS") ?: "continuum"
            keyPassword = System.getenv("CONTINUUM_KEY_PASSWORD") ?: "continuum-opensource"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        // Default: no SMS permissions, installs cleanly past Google Play Protect.
        create("standard") {
            dimension = "edition"
            buildConfigField("boolean", "FULL_EDITION", "false")
        }
        // Advanced: SMS inbox & sender (install via ADB).
        create("full") {
            dimension = "edition"
            versionNameSuffix = "-fullsms"
            buildConfigField("boolean", "FULL_EDITION", "true")
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("continuum")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("continuum")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // CameraX + ZXing QR Scanner
    implementation("androidx.camera:camera-core:1.4.0")
    implementation("androidx.camera:camera-camera2:1.4.0")
    implementation("androidx.camera:camera-lifecycle:1.4.0")
    implementation("androidx.camera:camera-view:1.4.0")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
