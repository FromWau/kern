plugins {
    id("kern-module")
}

// Not published (gradle.properties): helpers kern's own tests share, so a fix to one reaches every module's tests.
description = "Test helpers kern's own tests share: waiting in real time, starting a JVM child, running a shell."

kotlin {
    // Every target of the modules whose tests use it.
    kernWebTargets()

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(project(":host"))
            // api: Path.io bridges a kern Path to the kotlinx-io calls a test sets files up with.
            api(project(":path"))
        }
    }
}
