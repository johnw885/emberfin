plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.johnw.emberfin.ui"
    // 37.1: Compose 1.13 (BOM 2026.12) needs at least this API level.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 28
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions.unitTests.isReturnDefaultValues = true
}

dependencies {
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.tv.material)
    api(libs.coil.compose)
    // Pins lifecycle to the version :app uses (coil alone would pull an older, uncached one).
    implementation(libs.androidx.lifecycle.runtime.compose)

    testImplementation(libs.junit)
}
