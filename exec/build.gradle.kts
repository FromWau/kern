import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    id("kern-module")
}

description = "Child processes for Kotlin Multiplatform on the JVM and Linux: start a program with an argument list, " +
    "read its output as it arrives, and stop it when you decide to."

kotlin {
    compilerOptions {
        // SystemStarter is an expect object, which Kotlin still marks as Beta.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    kernLinuxArm64()

    // Starting a child is C, from src/nativeInterop/cinterop/spawn.def: only async-signal-safe calls may run between
    // fork and exec, and Kotlin is not one.
    targets.withType<KotlinNativeTarget>().configureEach {
        compilations.getByName("main").cinterops.create("spawn")
        // ForkSignalTest's signal handler, which has to be C as well.
        compilations.getByName("test").cinterops.create("forkProbe")
    }

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    sourceSets {
        commonMain.dependencies {
            // Which OS this is, the JVM's user and Node, answered once for every kern module.
            implementation(project(":host"))
            // api: start returns a Result.
            api(project(":result"))
            // api: a Command's working directory is a Path.
            api(libs.kotlinx.io.core)
            // The child's output decoded as every kern module decodes text.
            implementation(project(":text"))
            // The environment's entries and names by kern's one rule for them.
            implementation(project(":env"))
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":result-test"))
        }
    }
}
