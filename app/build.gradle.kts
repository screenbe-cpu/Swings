plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val ciCommit = System.getenv("GITHUB_SHA")?.take(7) ?: "local"

android {
    namespace = "com.swings.lab"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.swings.lab"
        minSdk = 29
        targetSdk = 34
        versionCode = ciRunNumber
        versionName = "0.4.$ciRunNumber"

        ndk {
            abiFilters.add("arm64-v8a")
        }

        buildConfigField("String", "BUILD_COMMIT", "\"$ciCommit\"")
        buildConfigField(
            "String",
            "UPDATE_METADATA_URL",
            "\"https://github.com/screenbe-cpu/Swings/releases/latest/download/version.json\""
        )
    }

    signingConfigs {
        getByName("debug") {
            val customKeystore = rootProject.file(".keystore/swings-debug.keystore")
            if (customKeystore.exists()) {
                storeFile = customKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.mlkit:pose-detection-accurate:18.0.0-beta5")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")

    testImplementation("junit:junit:4.13.2")
}
