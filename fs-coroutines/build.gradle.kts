import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("kern-module")
    id("kmp-device-tests")
}

description = "Coroutine helpers for kern:fs: a file lock that waits for another holder by suspending instead of " +
    "blocking the thread, and a flow of a file's changes."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    // The Win32 calls whose error the watch reads are C, from src/nativeInterop/cinterop/win32.def: each reads
    // GetLastError before returning, since Kotlin/Native's runtime may set the thread's last error before the next line.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.MINGW }
        .configureEach { compilations.getByName("main").cinterops.create("win32") }

    sourceSets {
        // JVM and Android watch a folder through the same java.nio WatchService.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        commonMain.dependencies {
            // Inotify's entry names decoded as every kern module decodes text.
            implementation(project(":text"))
            // Which OS this is, and the cause each errno and Windows error stands for, answered once for every kern
            // module.
            implementation(project(":host"))
            api(project(":fs"))
            // api: a watched folder is a kern Path.
            api(project(":path"))
            // The lock the one shared inotify instance's watches and reader take.
            implementation(libs.kotlinx.atomicfu)
            // api: changes() returns a Flow.
            api(libs.kotlinx.coroutines.core)
        }

        jvmMain.dependencies {
            // The inotify flags, the pollfd layout and C strings the FFM watcher hands libc.
            implementation(project(":ffm"))
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":fs-test"))
            implementation(project(":result-test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
