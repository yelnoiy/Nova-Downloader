plugins { alias(libs.plugins.kotlin.jvm) }

dependencies {
    api(libs.coroutines.core)
    api(libs.javax.inject)
    testImplementation(libs.junit)
}
