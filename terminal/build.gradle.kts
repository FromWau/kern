import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("kern-module")
}

description = "Terminal IO for Kotlin Multiplatform: stdout/stderr, stdin, tty and width detection, styled text, and " +
    "one ANSI colour policy that honours NO_COLOR, FORCE_COLOR and a piped handle."

kotlin {
    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and
    // every leaf under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    kernTerminalTargets()
    kernThreadedTest()

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    // The console read is C, from src/nativeInterop/cinterop/win32.def, so its GetLastError is read before Kotlin runs.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.MINGW }
        .configureEach { compilations.getByName("main").cinterops.create("win32") }

    // The Linux tests read what a closed pipe does to a process of its own: this binary, built from the test sources.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.LINUX }
        .configureEach {
            val target = this
            binaries.executable("pipeChild", listOf(NativeBuildType.DEBUG)) {
                compilation = compilations.getByName("test")
                entryPoint = "com.fromwau.kern.terminal.pipeChildMain"
            }
            tasks.withType<KotlinNativeTest>()
                .matching { it.name == "${target.name}Test" }
                .configureEach {
                    val child = target.binaries.getExecutable("pipeChild", NativeBuildType.DEBUG)
                    inputs.files(child.linkTaskProvider)
                    environment("KERN_TERMINAL_PIPE_CHILD", child.outputFile.absolutePath)
                }
        }

    kernWasiChildForJvmTests("pipeChild", "KERN_TERMINAL_WASI_PIPE_CHILD")

    sourceSets {
        commonMain.dependencies {
            // api: WriteError and ReadError carry host's SystemCause; host also reads errno numbers and says whether
            // this is Node, once for every kern module.
            api(project(":host"))
            // api: Terminal.readInRecords hands out each record as an OsString, and out and err write one.
            api(project(":path"))
            // api: Terminal.writeResult returns a Result.
            api(project(":result"))
            // api: StandardInput is marked with text's InternalKernApi, so opting in needs text in view.
            api(project(":text"))
            // NO_COLOR, COLUMNS and the rest read as every kern module reads the environment.
            implementation(project(":env"))
            implementation(libs.kotlinx.atomicfu)
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":terminal-test"))
            implementation(project(":result-test"))
            implementation(libs.kotlinx.coroutines.test)
        }

        // JVM and Android share their stdio wiring (the sinks that keep a failed write) and differ only in
        // the tty probe, so the shared half lives one level above both.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        // Every native target but Windows reports a closed pipe as EPIPE; Windows has its own rule.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("androidNativeMain") { dependsOn(posixMain) }
        whenPresent("appleMain") { dependsOn(posixMain) }
    }
}
