plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.annapet"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.annapet"
        minSdk = 26
        targetSdk = 34
        versionCode = 16
        versionName = "1.2.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

// 刻意零第三方相依：只用 Android framework + Kotlin stdlib。
// 好處是素材方在任何 Android Studio 開啟都能快速建置，APK 也小。
dependencies {
}
