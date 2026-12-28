plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val hasMapsWearSigning = listOf("MAPSWEAR_STORE_PASSWORD", "MAPSWEAR_KEY_ALIAS", "MAPSWEAR_KEY_PASSWORD").all { !System.getenv(it).isNullOrBlank() }


android {
    namespace = "com.sairahul.watchnmaps"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sairahul.watchnmaps"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasMapsWearSigning) {
            create("release") {
                storeFile = file("../signing.keystore")
                storePassword = System.getenv("MAPSWEAR_STORE_PASSWORD")
                keyAlias = System.getenv("MAPSWEAR_KEY_ALIAS")
                keyPassword = System.getenv("MAPSWEAR_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasMapsWearSigning) signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            if (hasMapsWearSigning) signingConfig = signingConfigs.getByName("release")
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
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    // GMS Wearable for Data Layer
    implementation("com.google.android.gms:play-services-wearable:18.1.0")
    // GMS Location for user tracking
    implementation("com.google.android.gms:play-services-location:21.0.1")

    // MapLibre vector maps with OpenFreeMap styles
    implementation("org.maplibre.gl:android-sdk-opengl:11.8.0")

    // Networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.10.1")

    // Timber for logging
    implementation("com.jakewharton.timber:timber:5.0.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}
