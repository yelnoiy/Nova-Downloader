plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.nova.downloader.engine"
}

dependencies {
    api(project(":core"))
    api(project(":database"))
    api(libs.okhttp)
    api(libs.work.runtime)
    api(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.work)
    ksp(libs.hiltx.compiler)
    implementation(libs.documentfile)
    api(libs.ytdl.library)
    api(libs.ytdl.ffmpeg)
    api(libs.coroutines.android)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.work.testing)
    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
