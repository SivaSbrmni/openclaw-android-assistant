plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.codex.mobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.codex.mobile"
        minSdk = 24
        // This GitHub/F-Droid sideload build executes the bundled Termux
        // bootstrap from app-private storage. Android's W^X enforcement blocks
        // that runtime for targetSdk 29+, so keep this route at API 28 until
        // the API 36 native-library extraction route is implemented.
        targetSdk = 28
        versionCode = 2
        versionName = "0.1.1-mobile-dev-station"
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

    // This artifact is the sideload/F-Droid runtime build, not a Play build.
    // The Play target check conflicts with the target-28 W^X-compatible route.
    lint {
        disable += "ExpiredTargetSdkVersion"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    // Don't compress bootstrap zip or server bundle in assets
    androidResources {
        noCompress += listOf("zip", "tar.gz")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.google.android.material:material:1.12.0")
}
