import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    id("kern-module")
}

description = "Unix domain sockets for Kotlin Multiplatform on the JVM and Linux: connect, listen, read lines or " +
    "bytes, write, and pass file descriptors, with every failure a typed error."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    // What Kotlin/Native's posix bindings lack, from src/nativeInterop/cinterop/socket.def: accept4 and the
    // non-blocking and close-on-exec flags glibc declares only with _GNU_SOURCE.
    targets.withType<KotlinNativeTarget>().configureEach {
        compilations.getByName("main").cinterops.create("socket")
    }

    sourceSets {
        commonMain.dependencies {
            // api: every read and write answers a Result.
            api(project(":result"))
            // api: reads suspend, and lines() is a Flow.
            api(libs.kotlinx.coroutines.core)
            // api: a folder listenPrivately cannot make is fs's FileError.
            api(project(":fs"))
            // api: a socket's address is a kern Path.
            api(project(":path"))
            // api: Unsupported says why with host's NativeUnavailable.
            api(project(":host"))
            // Lines follow kern's one UTF-8 rule.
            implementation(project(":text"))
            // The locks around each socket's queue and the shared epoll.
            implementation(libs.kotlinx.atomicfu)
        }

        jvmMain.dependencies {
            // The descriptor and message flags and the msghdr layout the FFM calls hand libc.
            implementation(project(":ffm"))
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":fs-test"))
            implementation(project(":result-test"))
        }
    }
}
