plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.nova.downloader"

    defaultConfig {
        applicationId = "com.nova.downloader"
        versionCode = 19
        versionName = "2.2.0"
        buildConfigField("String", "UPDATE_URL", "\"${providers.gradleProperty("novaUpdateUrl").getOrElse("")}\"")
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            // Kisisel kurulum: bu bilgisayardaki anahtarla imzalanir. Anahtar degisirse telefonlar guncellemeyi kuramaz.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    // yt-dlp ve FFmpeg ayri surec olarak calistirildigi icin diske acilmalidir.
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/DEPENDENCIES") }
    }
    lint { checkReleaseBuilds = false }
}

dependencies {
    listOf(":core", ":ui", ":database", ":download-engine", ":media-analyzer", ":platform-adapters",
        ":video-downloader", ":image-downloader", ":browser", ":settings").forEach { implementation(project(it)) }
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    ksp(libs.hiltx.compiler)
    implementation(libs.hilt.work)
    implementation(libs.hilt.navigation)
    implementation(libs.navigation.compose)
    implementation(libs.coil.gif)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation(libs.media3.ui)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.compose.test)
    testImplementation(libs.work.testing)
    testImplementation(libs.okhttp.mockwebserver)
    debugImplementation(libs.compose.test.manifest)
}
