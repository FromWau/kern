import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("kern-module")
}

description = "Where an app's config, data, state, cache and temp belong on every Kotlin Multiplatform target."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    // exec, which builds linuxArm64 where opted in, depends on dirs.
    kernLinuxArm64()
    kernWebTargets()

    // The account's profile folder is asked for in C, src/nativeInterop/cinterop/win32.def, which links userenv and reads
    // GetLastError before Kotlin runs.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.MINGW }
        .configureEach { compilations.getByName("main").cinterops.create("win32") }

    // Adding dependsOn edges by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    sourceSets {
        // Every target but Android, whose factory needs a Context, so BaseDirs.current() can make one without it.
        val withoutContextMain = create("withoutContextMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(withoutContextMain)
        nativeMain.get().dependsOn(withoutContextMain)
        webMain.get().dependsOn(withoutContextMain)
        wasmWasiMain.get().dependsOn(withoutContextMain)

        // Linux and Apple tell a private folder by its owner and mode bits, which Windows does not keep.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("appleMain") { dependsOn(posixMain) }

        commonMain.dependencies {
            // Which OS this is, the JVM's user and Node, answered once for every kern module.
            implementation(project(":host"))
            // A folder name's UTF-8 bytes counted as every kern module counts them.
            implementation(project(":text"))
            api(project(":result"))
            // api: every folder is a kern Path.
            api(project(":path"))
            // api: BaseDirs.fromXdg reads a Variables; the environment read as every kern module reads it.
            api(project(":env"))
        }

        commonTest.dependencies {
            implementation(project(":env-test"))
            implementation(project(":result-test"))
            implementation(project(":test-support"))
        }
    }
}
