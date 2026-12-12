plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.johnw.emberfin.data"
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

    testOptions.unitTests.isReturnDefaultValues = true
}

ksp {
    arg("room.generateKotlin", "true")
    // Each schema version is exported here and committed, so later versions can have tested migrations.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api(libs.jellyfin.core)
    implementation(libs.androidx.core.ktx)
    // The SDK logs through SLF4J but doesn't ship the API at runtime.
    implementation(libs.slf4j.api)
    // api: SharedHttp.base is an OkHttpClient that :playback and :app build on.
    api(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    api(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    api(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
}
