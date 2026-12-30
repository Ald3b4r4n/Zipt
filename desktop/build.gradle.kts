import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

val ziptVersion = rootProject.extra["ziptVersion"] as String

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// Interface Compose compartilhada com o Android (mesmo código-fonte).
sourceSets["main"].kotlin.srcDir("../ui/src/main/kotlin")

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.swing)
    val zstd = libs.zstd.jni.get()
    val zstdNative = if (System.getProperty("os.name").startsWith("Windows")) "win_amd64" else "linux_amd64"
    implementation("${zstd.module}:${zstd.version}:$zstdNative")
}

// Versão do app gerada a partir do Gradle.
val generateVersion = tasks.register("generateVersion") {
    val out = layout.buildDirectory.dir("generated/version")
    val v = ziptVersion
    inputs.property("version", v)
    outputs.dir(out)
    doLast {
        val f = out.get().file("app/zipt/desktop/BuildInfo.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("package app.zipt.desktop\n\nobject BuildInfo {\n    const val VERSION = \"$v\"\n}\n")
    }
}
sourceSets["main"].kotlin.srcDir(generateVersion)

compose.desktop {
    application {
        mainClass = "app.zipt.desktop.MainKt"
        jvmArgs += listOf("-Xms64m", "-Xmx1024m", "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8")

        nativeDistributions {
            // DLL + MSIX do menu do Windows 11, gerados por scripts/build-winshell.ps1.
            appResourcesRootDir.set(layout.buildDirectory.dir("appresources"))
            targetFormats(TargetFormat.Exe, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Zipt"
            packageVersion = ziptVersion
            // Só ASCII: o jpackage grava a descrição no .exe sem UTF-8.
            description = "Zipt file compressor"
            vendor = "Zipt"
            copyright = "Copyright 2026 Antonio Rafael. MIT License."
            licenseFile.set(rootProject.file("LICENSE"))
            modules("java.naming", "jdk.unsupported", "java.net.http", "java.prefs", "java.management", "jdk.crypto.ec", "jdk.zipfs")

            val ico = rootProject.file("art/zipt.ico")
            windows {
                iconFile.set(ico)
                menuGroup = "Zipt"
                menu = true
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // Fixo para que novas versões atualizem a instalação existente.
                upgradeUuid = "8b1f3c62-5d4e-4a9b-b7c1-2e6f0a9d3c51"
                listOf(
                    Triple("application/zip", "zip", "Arquivo ZIP"),
                    Triple("application/x-7z-compressed", "7z", "Arquivo 7Z"),
                    Triple("application/vnd.rar", "rar", "Arquivo RAR"),
                    Triple("application/x-tar", "tar", "Arquivo TAR"),
                    Triple("application/gzip", "gz", "Arquivo GZ"),
                    Triple("application/x-compressed-tar", "tgz", "Arquivo TGZ"),
                    Triple("application/vnd.ms-cab-compressed", "cab", "Gabinete CAB"),
                    Triple("application/x-bzip2", "bz2", "Arquivo BZ2"),
                    Triple("application/x-xz", "xz", "Arquivo XZ"),
                ).forEach { (mime, ext, label) -> fileAssociation(mime, ext, label, ico) }
            }
            linux {
                iconFile.set(rootProject.file("art/zipt.png"))
                packageName = "zipt"
                debMaintainer = "ald3b4r4n@users.noreply.github.com"
                menuGroup = "Utility"
            }
        }
    }
}

// Capturas das telas para revisão visual (não entram no pacote).
dependencies {
    testImplementation(compose.desktop.currentOs)
}
tasks.register<JavaExec>("screenshots") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.zipt.desktop.ScreenshotsKt")
    args(providers.gradleProperty("shotsDir").orElse(layout.buildDirectory.dir("screenshots").get().asFile.absolutePath).get())
}
