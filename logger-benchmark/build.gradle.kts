// Not published: measures what a log call costs the thread that logs, and how fast each sink drains. Run with
// `./gradlew :logger-benchmark:benchmark`, and on Linux without a JVM with
// `./gradlew :logger-benchmark:runContentionReleaseExecutableLinuxX64`. Neither says much on a busy machine, and the
// numbers of two versions compare only when they run in turns.

import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    alias(libs.plugins.kotlinAllOpen)
    alias(libs.plugins.kotlinxBenchmark)
}

val buildJdk = libs.versions.jdk.build.get().toInt()

kotlin {
    jvmToolchain(buildJdk)
    jvm()
    linuxX64 {
        binaries.executable("contention", listOf(NativeBuildType.RELEASE)) {
            entryPoint = "com.fromwau.kern.logger.benchmark.main"
        }
    }

    sourceSets {
        jvmMain.dependencies {
            implementation(project(":logger-file"))
            implementation(libs.kotlinx.benchmark.runtime)
        }
        linuxX64Main.dependencies {
            implementation(project(":logger"))
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

// JMH subclasses each @State class, which Kotlin makes final.
allOpen {
    annotation("org.openjdk.jmh.annotations.State")
}

benchmark {
    targets {
        register("jvm")
    }
    configurations {
        named("main") {
            mode = "avgt"
            outputTimeUnit = "ns"
            warmups = 3
            iterations = 5
            iterationTime = 1
            iterationTimeUnit = "s"
        }
    }
}

// Sustained load rather than per-call averages: many threads, a million entries, and a check of the file after.
tasks.register<JavaExec>("stress") {
    description = "Logs from many threads at once into a FileSink and checks every line that lands in the file."
    group = "verification"
    val main = kotlin.jvm().compilations.getByName("main")
    classpath = files(main.output.allOutputs, main.runtimeDependencyFiles)
    mainClass = "com.fromwau.kern.logger.benchmark.StressKt"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(buildJdk) }
    workingDir = projectDir
    providers.gradleProperty("entries").orNull?.let { args(it) }
}
