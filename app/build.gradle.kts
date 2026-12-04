plugins {
    id("com.android.application")
}

android {
    namespace = "com.fayyeon.livenotif"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.fayyeon.livenotif"
        minSdk = 26
        targetSdk = 33
        versionCode = 2
        versionName = "1.2"
    }

    flavorDimensions += "design"
    productFlavors {
        create("oneui") {
            dimension = "design"
        }
        create("aosp") {
            dimension = "design"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
}
