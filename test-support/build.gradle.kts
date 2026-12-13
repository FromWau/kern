plugins {
    id("kern-module")
}

// Not published (gradle.properties): helpers kern's own tests share, so a fix to one reaches every module's tests.
description = "Test helpers kern's own tests share: waiting in real time, starting a JVM child, running a shell."

kotlin {
    // Every target of the modules whose tests use it.
    kernAllTargets()

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(project(":host"))
        }
    }
}
