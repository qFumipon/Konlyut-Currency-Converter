plugins {
    id("org.jetbrains.kotlin.jvm")
    `java-library`
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    api("com.google.code.gson:gson:2.15.0")
    testImplementation("junit:junit:4.13.2")
}
tasks.withType<Test>().configureEach {
    systemProperty("konlyut.liveRates", providers.gradleProperty("konlyut_liveRates").orElse("false").get())
}
