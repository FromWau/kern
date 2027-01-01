import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("kern-module")
}

// Not published (gradle.properties): helpers kern's own tests share, so a fix to one reaches every module's tests.
description = "Test helpers kern's own tests share: waiting in real time, starting a JVM child, running a shell."

kotlin {
    // Declaring a source set by hand switches the default hierarchy off; re-applying it keeps nativeMain and its leaves.
    applyDefaultHierarchyTemplate()

    // Every target of the modules whose tests use it.
    kernWebTargets()

    // The EINTR tests' signal handler and the thread sending the signals, which have to be C: a Kotlin handler cannot
    // run at any moment a signal lands. Not in fs, whose tests use fs-test: a cinterop of theirs for two Linux targets
    // makes commonizeCInterop wait for itself, which fails every publish.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.LINUX }
        .configureEach { compilations.getByName("main").cinterops.create("interrupts") }

    sourceSets {
        // The helpers that run a POSIX shell.
        val linuxAndMacosMain = create("linuxAndMacosMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(linuxAndMacosMain)
        whenPresent("macosMain") { dependsOn(linuxAndMacosMain) }

        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(project(":host"))
            // api: Path.io bridges a kern Path to the kotlinx-io calls a test sets files up with.
            api(project(":path"))
        }
    }
}
