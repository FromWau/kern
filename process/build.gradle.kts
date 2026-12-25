import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("kern-module")
}

description = "Shutdown requests for Kotlin Multiplatform: one handler on an ordinary thread, or a flag your loop " +
    "polls, for Ctrl-C, SIGTERM and SIGHUP, then the shell's 128+N exit code."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()
    appleDeviceSourceSets()

    kernWebTargets()
    kernThreadedTest().dependencies {
        implementation(libs.kotlinx.coroutines.core)
    }

    // The signal handler is C, from src/nativeInterop/cinterop/signals.def: Kotlin may not run inside one.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family != Family.MINGW }
        .configureEach { compilations.getByName("main").cinterops.create("signals") }

    // The Linux and macOS tests read signal state through C, src/linuxAndMacosTest/cinterop/probes.def, since the two
    // declare its structs differently.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.LINUX || it.konanTarget.family == Family.OSX }
        .configureEach {
            compilations.getByName("test").cinterops.create("probes") {
                definitionFile.set(project.file("src/linuxAndMacosTest/cinterop/probes.def"))
            }
        }

    // The Linux tests fail an install's sigaction on request, and hold a handler's write, from
    // src/linuxTest/cinterop/failingSigaction.def, which replaces sigaction and write in the test binaries only.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.LINUX }
        .configureEach {
            compilations.getByName("test").cinterops.create("failingSigaction") {
                definitionFile.set(project.file("src/linuxTest/cinterop/failingSigaction.def"))
            }
        }

    // The console handler is installed from C, src/nativeInterop/cinterop/win32.def, so its GetLastError is read before
    // Kotlin runs.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.MINGW }
        .configureEach { compilations.getByName("main").cinterops.create("win32") }

    // The Linux, macOS and mingw tests run child processes: this binary, built from the test sources. The mingw test finds
    // its child next to itself, the others by the variable that names it.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family in setOf(Family.LINUX, Family.OSX, Family.MINGW) }
        .configureEach {
            testChild("shutdownChild", "KERN_PROCESS_CHILD")
            // SIGPIPE and SIGXFSZ, which this one raises, do not exist on Windows.
            if (konanTarget.family != Family.MINGW) testChild("writeSignalsChild", "KERN_PROCESS_WRITE_CHILD")
            // It replaces glibc's sigaction.
            if (konanTarget.family == Family.LINUX) testChild("failedInstallChild", "KERN_PROCESS_FAILED_INSTALL_CHILD")
        }

    kernWasiChildForJvmTests("exitChild", "KERN_PROCESS_WASI_EXIT_CHILD") {
        defaultSourceSet.dependencies { implementation(project(":terminal")) }
    }

    sourceSets {
        // SIGPIPE ends a process on Linux and every Apple platform alike.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("appleMain") { dependsOn(posixMain) }

        // Shutdown requests come as signals on Linux and macOS; no signal reaches an iOS, tvOS or watchOS app.
        val linuxAndMacosMain = create("linuxAndMacosMain") {
            dependsOn(posixMain)
        }
        linuxMain.get().dependsOn(linuxAndMacosMain)
        whenPresent("macosMain") { dependsOn(linuxAndMacosMain) }

        // The signal tests and their child processes.
        val linuxAndMacosTest = create("linuxAndMacosTest") {
            dependsOn(nativeTest.get())
        }
        linuxTest.get().dependsOn(linuxAndMacosTest)
        whenPresent("macosTest") { dependsOn(linuxAndMacosTest) }

        commonMain.dependencies {
            // Whether this is Node, an errno's cause, a signal's exit code and the uncaught-exception report, answered
            // once for every kern module.
            implementation(project(":host"))
            // api: onShutdownRequest returns a Result.
            api(project(":result"))
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":result-test"))
            // The README's closed-pipe sample writes through kern:terminal; the Linux tests quote with its shellQuoted.
            implementation(project(":terminal"))
        }
    }
}

/** A program from the test sources, whose main is `<name>Main`, linked before this target's tests and named to them. */
fun KotlinNativeTarget.testChild(name: String, variable: String) {
    binaries.executable(name, listOf(NativeBuildType.DEBUG)) {
        compilation = compilations.getByName("test")
        entryPoint = "com.fromwau.kern.process.${name}Main"
    }
    val child = binaries.getExecutable(name, NativeBuildType.DEBUG)
    tasks.withType<KotlinNativeTest>()
        .matching { it.name == "${targetName}Test" }
        .configureEach {
            inputs.files(child.linkTaskProvider)
            environment(variable, child.outputFile.absolutePath)
        }
}
