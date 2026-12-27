import java.io.File
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.LinkOption

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Robolectric's native ICU loader treats percent-encoded archive URLs as paths.
// Keep the real cache project-local; use one ASCII symlink only for its URL.
val testCacheRoot = rootProject.file(".toolchain/test-user/m2")
val testCacheKey = MessageDigest.getInstance("SHA-256")
    .digest(rootProject.rootDir.absolutePath.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
val testCacheAlias = File("/private/tmp/simo-robolectric-$testCacheKey")

android {
    namespace = "io.github.reyanna.simo"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "io.github.reyanna.simo.android"
        minSdk = 29
        targetSdk = 36
        versionCode = 10
        versionName = "0.1.5-android.10-dev"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs.getByName("debug") {
        storeFile = rootProject.file(".toolchain/android-user/debug.keystore")
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.pickFirsts += setOf("META-INF/AL2.0", "META-INF/LGPL2.1") }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Android's cached libcore Linux instance cannot change Robolectric shadow
            // class mid-JVM. Run directory-fsync tests and native graphics in their
            // own test JVMs; all groups are required by scripts/check.sh.
            val group = providers.gradleProperty("simoTestGroup").orElse("core").get()
            when (group) {
                "core" -> it.filter { excludeTestsMatching("*.BackupAndroidTest"); excludeTestsMatching("*.UiHost*") }
                "backup" -> it.filter { includeTestsMatching("*.BackupAndroidTest") }
                "ui" -> {
                    it.filter { includeTestsMatching("*.UiHost*"); excludeTestsMatching("*.UiHostImeTest") }
                    it.systemProperty("robolectric.enabledSdks", "29")
                }
                "ui36" -> {
                    it.filter { includeTestsMatching("*.UiHostImeTest"); includeTestsMatching("*.UiHostApplicationRenderTest") }
                    it.systemProperty("robolectric.enabledSdks", "36")
                }
                else -> error("Unknown simoTestGroup: $group")
            }
            if (group != "core") {
                it.reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/test${group.replaceFirstChar(Char::uppercase)}"))
                it.reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/test${group.replaceFirstChar(Char::uppercase)}"))
            }
            it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
            it.maxHeapSize = "2g"
            it.maxParallelForks = 1
            it.systemProperty("user.home", rootProject.file(".toolchain/test-user").absolutePath)
            it.systemProperty("maven.repo.local", testCacheAlias.absolutePath)
            it.systemProperty("java.io.tmpdir", rootProject.file(".toolchain/test-tmp").absolutePath)
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            it.systemProperty("robolectric.bindRealServices", "true")
            it.systemProperty("simo.screenshot.dir", rootProject.file("validation/ui-host").absolutePath)
            it.jvmArgs(listOf("java.lang", "java.util", "java.io", "java.net", "java.security", "java.text", "jdk.internal.access").map { part -> "--add-opens=java.base/$part=ALL-UNNAMED" })
            it.jvmArgs("--add-opens=java.desktop/java.awt.font=ALL-UNNAMED", "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED")
            it.doFirst {
                testCacheRoot.mkdirs(); rootProject.file(".toolchain/test-tmp").mkdirs()
                val alias = testCacheAlias.toPath()
                if (Files.exists(alias, LinkOption.NOFOLLOW_LINKS)) {
                    check(Files.isSymbolicLink(alias) && Files.readSymbolicLink(alias) == testCacheRoot.toPath())
                } else Files.createSymbolicLink(alias, testCacheRoot.toPath())
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Reproducible input for license/notice collection: only packaged runtime artifacts.
tasks.register("writeThirdPartyArtifacts") {
    doLast {
        val artifacts = configurations.getByName("debugRuntimeClasspath").resolvedConfiguration.resolvedArtifacts
            .sortedBy { it.moduleVersion.id.toString() }.map {
                mapOf("coordinate" to it.moduleVersion.id.toString(), "file" to it.file.absolutePath)
            }
        rootProject.file(".toolchain/runtime-artifacts.json").writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(artifacts)))
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.11.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.commonmark:commonmark:0.33.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.hierynomus:smbj:0.14.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
        // PDFBox and SMBJ must use one Bouncy Castle family: both contain
        // org.bouncycastle classes, so jdk15to18 and jdk18on cannot coexist.
        exclude(group = "org.bouncycastle")
    }
    implementation("org.bouncycastle:bcpkix-jdk18on:1.79")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.9")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("androidx.media3:media3-transformer:1.8.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.8.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
