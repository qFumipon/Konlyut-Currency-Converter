import java.util.zip.ZipFile
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
    testImplementation("junit:junit:4.13.2")
}

val productVersion = providers.fileContents(layout.projectDirectory.file("version.txt")).asText.map { it.trim() }
tasks.processResources {
    inputs.property("productVersion", productVersion)
    filesMatching("konlyut-version.txt") { expand("productVersion" to productVersion.get()) }
}

compose.desktop {
    application {
        mainClass = "com.maxim.currency.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.AppImage)
            packageName = "Konlyut"
            packageVersion = productVersion.get()
            description = "Konlyut Currency Converter"
            vendor = "Konlyut"
            modules("java.net.http", "java.desktop", "java.logging", "java.naming", "jdk.crypto.ec")
        }
    }
}

tasks.register("windowsRuntimeLicenses") {
    val runtime = configurations.runtimeClasspath
    val notices = layout.buildDirectory.dir("runtime-notices")
    inputs.files(runtime)
    outputs.dir(notices)
    doLast {
        val destination = notices.get().asFile.apply { mkdirs() }
        val candidates = Regex("""(?:LICENSE|NOTICE|COPYING|THIRD[-_]PARTY(?:[-_]NOTICES)?|ASL2\.0|LGPL2\.1)(?:[-_](?:APACHE|MIT|BSD|GPL|LGPL|[0-9.]+))?(?:\.(?:txt|md|html))?""",
            RegexOption.IGNORE_CASE)
        val artifacts = runtime.get().resolvedConfiguration.resolvedArtifacts
            .filter { it.file.extension == "jar" && it.moduleVersion.id.version != "unspecified" }
            .sortedBy { it.moduleVersion.id.toString() }
        destination.resolve("COMPONENTS.txt").writeText(artifacts.map { it.moduleVersion.id.toString() }
            .distinct().joinToString("\n", postfix = "\n"))
        destination.resolve("MAVEN-LICENSES.txt").bufferedWriter().use { output ->
            for (artifact in artifacts) ZipFile(artifact.file).use { jar ->
                for (entry in jar.entries().asSequence().filter {
                    !it.isDirectory && candidates.matches(it.name.substringAfterLast('/'))
                }) {
                    output.appendLine("=== " + artifact.moduleVersion.id + " / " + entry.name + " ===")
                    jar.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.copyTo(output) }
                    output.appendLine().appendLine()
                }
            }
        }
    }
}

tasks.register<JavaExec>("probeRates") {
    group = "verification"
    description = "One-time HTTP and parser check for the three public rate sources"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.maxim.currency.desktop.RateProbeKt")
}
