import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinJsBinaryMode
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.wasmtime.WasmtimeEnvSpec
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

    kernTerminalTargets()
    kernThreadedTest().dependencies {
        implementation(libs.kotlinx.coroutines.core)
    }

    // The signal handler is C, from src/nativeInterop/cinterop/signals.def: Kotlin may not run inside one.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family != Family.MINGW }
        .configureEach { compilations.getByName("main").cinterops.create("signals") }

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

    // The Linux and mingw tests send shutdown requests to a child process: this binary, built from the test sources.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.LINUX || it.konanTarget.family == Family.MINGW }
        .configureEach {
            val target = this
            binaries.executable("shutdownChild", listOf(NativeBuildType.DEBUG)) {
                compilation = compilations.getByName("test")
                entryPoint = "com.fromwau.kern.process.shutdownChildMain"
            }
            // The write-signal child is Linux only: SIGPIPE and SIGXFSZ, which it raises, do not exist on Windows.
            val linux = target.konanTarget.family == Family.LINUX
            if (linux) {
                binaries.executable("writeSignalsChild", listOf(NativeBuildType.DEBUG)) {
                    compilation = compilations.getByName("test")
                    entryPoint = "com.fromwau.kern.process.writeSignalsChildMain"
                }
            }
            tasks.withType<KotlinNativeTest>()
                .matching { it.name == "${target.name}Test" }
                .configureEach {
                    val child = target.binaries.getExecutable("shutdownChild", NativeBuildType.DEBUG)
                    inputs.files(child.linkTaskProvider)
                    if (linux) {
                        // The mingw test finds the child next to itself instead.
                        environment("KERN_PROCESS_CHILD", child.outputFile.absolutePath)
                        val writeChild = target.binaries.getExecutable("writeSignalsChild", NativeBuildType.DEBUG)
                        inputs.files(writeChild.linkTaskProvider)
                        environment("KERN_PROCESS_WRITE_CHILD", writeChild.outputFile.absolutePath)
                    }
                }
        }

    // The JVM tests run this child under Node and wasmtime, as a WASI test cannot start a process.
    @OptIn(ExperimentalWasmDsl::class)
    wasmWasi {
        val main = compilations.getByName("main")
        val exitChild = compilations.create("exitChild") {
            associateWith(main)
            defaultSourceSet.dependencies { implementation(project(":terminal")) }
        }
        val binary = binaries.executable(exitChild).single { it.mode == KotlinJsBinaryMode.DEVELOPMENT }
        val module = binary.linkTask.flatMap { link ->
            link.destinationDirectory.file(link.compilerOptions.moduleName.map { "$it.wasm" })
        }
        val node = project.the<WasmNodeJsEnvSpec>()
        val wasmtime = project.the<WasmtimeEnvSpec>()
        tasks.withType<Test>().matching { it.name == "jvmTest" || it.name == "jvmTestOnTarget" }.configureEach {
            dependsOn(
                with(node) { project.nodeJsSetupTaskProvider },
                with(wasmtime) { project.wasmtimeSetupTaskProvider },
            )
            inputs.files(binary.linkTask)
            val nodeExecutable = node.executable
            val wasmtimeExecutable = wasmtime.executable
            doFirst {
                environment("KERN_PROCESS_WASI_EXIT_CHILD", module.get().asFile.absolutePath)
                environment("KERN_NODE", nodeExecutable.get())
                environment("KERN_WASMTIME", wasmtimeExecutable.get())
            }
        }
    }

    sourceSets {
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

        // Linux and androidNative share the sigaction handler; mingw has console control events instead.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("androidNativeMain") { dependsOn(posixMain) }
    }
}
