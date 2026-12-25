import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("kern-module")
}

description = "Path helpers for Kotlin Multiplatform that report failures as typed errors instead of throwing: " +
    "build file paths, read, write by rename or in place, append, list, walk, move, delete and lock files, and " +
    "claim a run's temp folder."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    // Node.js reaches files through webMain, shared by JS and wasmJs, and WASI through wasmWasiMain's preview1 calls; a
    // browser answers Unsupported.
    kernWebTargets()

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom sets below keeps both.
    applyDefaultHierarchyTemplate()
    appleDeviceSourceSets()

    jvm {
        compilerOptions {
            // An invokedynamic call that first runs on a full heap fails ever after, and with it each write of a log.
            freeCompilerArgs.addAll("-Xlambdas=class", "-Xwhen-expressions=inline")
        }
    }

    // The Win32 calls whose error kern reads are C, from src/nativeInterop/cinterop/win32.def: each reads GetLastError
    // before returning, since Kotlin/Native's runtime may set the thread's last error before the next Kotlin line.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.MINGW }
        .configureEach { compilations.getByName("main").cinterops.create("win32") }

    // openat for macOS, whose Kotlin/Native binding leaves it out, from src/nativeInterop/cinterop/openat.def.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.OSX }
        .configureEach { compilations.getByName("main").cinterops.create("openat") }

    // The EINTR tests' signal handler and the thread sending the signals, which have to be C: a Kotlin handler cannot
    // run at any moment a signal lands.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.LINUX }
        .configureEach { compilations.getByName("test").cinterops.create("interrupts") }

    sourceSets {
        // JVM and Android look paths up through the same java.nio call, which is the one API here that keeps a
        // missing file apart from one it may not look at.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)
        jvmAndroidMain.dependencies {
            // The JVM's libc calls, and the open flags, numbered per Linux CPU, that Android's OsConstants lacks.
            implementation(project(":ffm"))
            // java.nio resolves a relative path against its lossy user.dir, so fs starts it from the system's own.
            implementation(project(":env"))
        }

        // Linux and Apple lock a file with fcntl, which Windows does not have; mingw keeps its own LockFileEx.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("appleMain") { dependsOn(posixMain) }

        // The tests' own POSIX helpers, such as a raw symlink(2), for Linux and Apple alike.
        val posixTest = create("posixTest") {
            dependsOn(nativeTest.get())
        }
        linuxTest.get().dependsOn(posixTest)
        whenPresent("appleTest") { dependsOn(posixTest) }

        commonMain.dependencies {
            // api: FileError carries host's SystemCause, the one meaning of an errno for every kern module.
            api(project(":host"))
            // Text written, read and its names counted as UTF-8, as every kern module does it.
            implementation(project(":text"))
            // api: AppDirs and Path appear in the public signatures, and FileError is a ResultError.
            api(project(":dirs"))
            api(project(":result"))
            api(project(":path"))
            // api: reads and writes stream through kotlinx-io's Buffer, RawSource and RawSink.
            api(libs.kotlinx.io.core)
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":fs-test"))
            implementation(project(":result-test"))
            implementation(libs.kotlinx.coroutines.test)
        }

        wasmWasiTest.dependencies {
            // The WASI preopen driver test reads TMPDIR.
            implementation(project(":env"))
        }
    }
}

val uidProcTestClass = "com.fromwau.kern.fs.CurrentUserIdProcJvmTest"

val jvmTestWithoutTempFolder = tasks.register<Test>("jvmTestWithoutTempFolder") {
    description = "Runs the uid test with java.io.tmpdir naming a folder that does not exist."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    val jvmTest = tasks.named<Test>("jvmTest")
    testClassesDirs = files(jvmTest.map { it.testClassesDirs })
    classpath = files(jvmTest.map { it.classpath })
    javaLauncher = jvmTest.flatMap { it.javaLauncher }
    useJUnitPlatform()
    filter.includeTestsMatching(uidProcTestClass)
    systemProperty("java.io.tmpdir", layout.buildDirectory.dir("missing-tmpdir").get().asFile.path)
}
tasks.named("check") { dependsOn(jvmTestWithoutTempFolder) }

// Node 26.9 is the first to have node:ffi without a flag, which fs takes its locks through; Kotlin's own Node is older.
val nodeWithFfi = "26.15.0"
plugins.withType<NodeJsPlugin> { the<NodeJsEnvSpec>().version = nodeWithFfi }
plugins.withType<WasmNodeJsPlugin> { the<WasmNodeJsEnvSpec>().version = nodeWithFfi }

// The WASI tests get /tmp pre-opened, which is where TMPDIR points.
wasiTestPreopen()

tasks.withType<KotlinJsTest>().configureEach {
    // A browser has no files, so every other test would fail on its scratch folder.
    if (name.endsWith("BrowserTest")) {
        filter.includeTestsMatching("*.BrowserGateTest.*")
        filter.excludeTestsMatching("*.on Node the gate lets a path through*")
    }
    // node:ffi warns that it is experimental on first use.
    nodeJsArgs += "--disable-warning=ExperimentalWarning"
    // Node awaits it before it loads the tests, so none of them is timed while Python starts.
    val pythonLocks = layout.projectDirectory.file("src/webTest/node/pythonLocks.mjs").asFile
    inputs.file(pythonLocks).withPropertyName("pythonLocks").withPathSensitivity(PathSensitivity.RELATIVE)
    nodeJsArgs += "--import=${pythonLocks.toURI()}"
}
