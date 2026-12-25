plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

application {
    mainClass.set("com.nova.downloader.patch.PatchToolKt")
    // Eski ve yeni APK ile arama tablosu bellekte tutulur.
    applicationDefaultJvmArgs = listOf("-Xmx2500m")
}

dependencies {
    api(project(":core"))
    testImplementation(libs.junit)
}
