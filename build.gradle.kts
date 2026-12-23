import com.android.build.gradle.BaseExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

// Butun moduller ayni SDK ve Java surumunu kullanir.
subprojects {
    val configureAndroid = Action<Plugin<Any>> {
        extensions.configure<BaseExtension>("android") {
            compileSdkVersion(35)
            defaultConfig { minSdk = 29; targetSdk = 35 }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            testOptions.unitTests.isIncludeAndroidResources = true
            testOptions.unitTests.all {
                it.maxHeapSize = "2g"; it.maxParallelForks = 3
                // Turkce Windows'ta "windows" -> "wi-sizndows" donusumu yerel kitaplik adlarini bozuyor.
                it.jvmArgs("-Duser.language=en", "-Duser.country=US", "-Dfile.encoding=UTF-8")
            }
        }
    }
    pluginManager.withPlugin("com.android.library") { configureAndroid.execute(plugins.getPlugin("com.android.library") as Plugin<Any>) }
    pluginManager.withPlugin("com.android.application") { configureAndroid.execute(plugins.getPlugin("com.android.application") as Plugin<Any>) }
    pluginManager.withPlugin("java") {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
    }
    tasks.withType<KotlinCompile>().configureEach { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
}
