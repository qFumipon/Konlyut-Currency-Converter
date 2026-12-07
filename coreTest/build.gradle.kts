plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.maxim.currency"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.maxim.currency.multiplatformtest"
        minSdk = 26
        targetSdk = 37
        versionCode = providers.gradleProperty("konlyut.androidVersionCode").get().toInt()
        versionName = "${providers.gradleProperty("konlyut.productVersion").get()}-core-test"
        buildConfigField("String", "UPDATE_REPOSITORY", "\"\"")
    }
    sourceSets.named("main") {
        kotlin.directories.add(rootProject.file("app/src/main/java").absolutePath)
        res.srcDir(rootProject.file("app/src/main/res"))
        assets.srcDir(rootProject.file("app/src/main/assets"))
        assets.srcDir(rootProject.file("shared/src/main/resources"))
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = true }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":shared"))
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.google.code.gson:gson:2.15.0")
}
