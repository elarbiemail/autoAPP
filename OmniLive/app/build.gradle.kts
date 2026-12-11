plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.elarbi.omnilive"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.elarbi.omnilive"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1) + 100
        versionName = "2.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    signingConfigs {
        create("release") {
            // Clé de test publique (dépôt public) ; une clé privée peut la remplacer
            // via la variable OMNILIVE_KEYSTORE (secret GitHub décodé dans le workflow).
            storeFile = file(System.getenv("OMNILIVE_KEYSTORE") ?: "../omnilive-public.keystore")
            storePassword = "omnilive"
            keyAlias = "omnilive"
            keyPassword = "omnilive"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.videolan.android:libvlc-all:3.6.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    val hk = "0.20.3"
    implementation("com.github.HaishinKit.HaishinKit~kt:haishinkit:$hk")
    implementation("com.github.HaishinKit.HaishinKit~kt:rtmp:$hk")
    implementation("com.github.HaishinKit.HaishinKit~kt:srt:$hk")
    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
