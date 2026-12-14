import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.4.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.0"
    id("org.jetbrains.compose") version "1.12.2"
}

// The Android app's version, so the About row on the bottom screen matches the APK it came from.
val releaseVersion: String = Regex("""val releaseVersion = "([^"]+)"""")
    .find(rootDir.resolve("../../app/build.gradle.kts").readText())
    ?.groupValues?.get(1) ?: "0.0.0"

val generatedDir = layout.buildDirectory.dir("generated/buildconfig")
val appSourcesDir = layout.buildDirectory.dir("generated/appsrc")

// Two more of Josh's files that the companion calls and that build on the desktop as they are
// (GameFont reads the font through the AssetManager stand-in). Copied, not edited.
val importAppSources by tasks.registering(Copy::class) {
    from("../../app/src/main/java") {
        include("org/openmw/ui/theme/GameFont.kt", "org/openmw/ui/page/mod/LoadOrder.kt")
    }
    into(appSourcesDir)
}

val generateBuildConfig by tasks.registering {
    val out = generatedDir
    val version = releaseVersion
    inputs.property("version", version)
    outputs.dir(out)
    doLast {
        val f = out.get().file("org/openmw/BuildConfig.kt").asFile
        f.parentFile.mkdirs()
        f.writeText(
            """
            |package org.openmw
            |
            |object BuildConfig {
            |    const val RELEASE_VERSION = "$version"
            |    const val DEBUG = false
            |}
            |""".trimMargin()
        )
    }
}

kotlin {
    jvmToolchain(21)
    sourceSets {
        main {
            // Josh's companion package, compiled as is. Nothing in app/ is edited for Linux.
            kotlin.srcDir("../../app/src/main/java/org/openmw/companion")
            kotlin.srcDir(generatedDir)
            kotlin.srcDir(appSourcesDir)
        }
    }
    compilerOptions {
        freeCompilerArgs.add("-opt-in=kotlinx.coroutines.InternalCoroutinesApi")
    }
}

tasks.named("compileKotlin") { dependsOn(generateBuildConfig, importAppSources) }

sourceSets {
    main {
        resources.srcDir("src/main/resources")
    }
}

// The splash and the corner icon come from the Android res folder, so they never drift.
val copyAndroidDrawables by tasks.registering(Copy::class) {
    from("../../app/src/main/res/drawable") {
        include("openmw_ds_splash.png", "apps_24dp.xml", "keyboard_24dp_e8eaed_fill0_wght400_grad0_opsz24.xml")
    }
    into(layout.buildDirectory.dir("generated/res/drawable"))
}
sourceSets.main { resources.srcDir(layout.buildDirectory.dir("generated/res")) }
tasks.named("processResources") { dependsOn(copyAndroidDrawables) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.foundation)
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20250517")
}

compose.desktop {
    application {
        mainClass = "org.openmw.linux.MainKt"
        jvmArgs += listOf("-Xss4m", "-XX:+UseSerialGC", "-Xmx768m")
        nativeDistributions {
            targetFormats(TargetFormat.AppImage)
            packageName = "openmw-ds-bottom"
            packageVersion = releaseVersion.substringBefore('-')
            modules("java.desktop", "java.logging", "jdk.unsupported")
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}
