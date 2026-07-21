plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.yimstar9.h200"
    compileSdk = 35

    dependencies {
        val media3Version = "1.9.4"
        implementation("androidx.media3:media3-common:$media3Version")
        implementation("androidx.media3:media3-exoplayer:$media3Version")
        implementation("androidx.media3:media3-ui:$media3Version")
    }

    defaultConfig {
        applicationId = "com.yimstar9.h200"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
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
}
