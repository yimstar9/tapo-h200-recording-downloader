plugins {
    id("com.android.application")
    id("com.chaquo.python")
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
        implementation("androidx.media3:media3-transformer:$media3Version")
    }

    defaultConfig {
        applicationId = "com.yimstar9.h200"
        minSdk = 29
        targetSdk = 35
        versionCode = 9
        versionName = "1.5-direct-settings"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        getByName("debug") {
            // CI: sign with the same debug key as the installed app so builds install as updates.
            System.getenv("DEBUG_KEYSTORE")?.let { storeFile = file(it) }
        }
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

chaquopy {
    defaultConfig {
        version = "3.13"
        buildPython("python3.13")
        pip {
            install("pytapo==3.4.18")
            install("aiofiles==25.1.0")
        }
    }
}
