plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.johnw.emberfin.playback"
    // 37.1: Compose 1.13 (BOM 2026.12) needs at least this API level.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Plain-Kotlin unit tests; android.util.Log calls return defaults instead of throwing.
    testOptions.unitTests.isReturnDefaultValues = true
}

dependencies {
    implementation(project(":core:data"))
    api(libs.media3.exoplayer)
    implementation(libs.media3.decoder)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
    api(libs.media3.session)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}
