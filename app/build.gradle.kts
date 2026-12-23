plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val admobAppId = (project.findProperty("ADMOB_APP_ID") as String?)?.takeIf { it.isNotBlank() }
    ?: System.getenv("ADMOB_APP_ID")?.takeIf { it.isNotBlank() }
    ?: "ca-app-pub-3940256099942544~3347511713"

val admobBannerId = (project.findProperty("ADMOB_BANNER_ID") as String?)?.takeIf { it.isNotBlank() }
    ?: System.getenv("ADMOB_BANNER_ID")?.takeIf { it.isNotBlank() }
    ?: "ca-app-pub-3940256099942544/6300978111"

android {
    namespace = "com.toanbb.opendroidcam"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.toanbb.opendroidcam"
        minSdk = 24
        targetSdk = 36
        versionCode = 10
        versionName = "1.1.3"

        manifestPlaceholders["admobAppId"] = admobAppId
        buildConfigField("String", "ADMOB_BANNER_UNIT_ID", "\"$admobBannerId\"")

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        val ksPath = System.getenv("ANDROID_KEYSTORE_PATH")
        if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.mlkit.segmentation.selfie)
    implementation(libs.play.services.ads)
    implementation(libs.guava)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
}
