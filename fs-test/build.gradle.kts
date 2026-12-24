import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin

plugins {
    id("kern-module")
}

description = "Test helpers for kern:fs: a fresh scratch folder under the temp folder TMPDIR names, symlinks, " +
    "hard links, permission bits and FIFOs made with fs's typed FileError, and the leftovers a killed write leaves."

kotlin {
    // Node.js makes its files through fs's webMain and WASI through fs's preview1 calls; a browser answers Unsupported.
    kernWebTargets()
    js {
        // The fs module's own tests are bundled as kern-fs-test, the name this module's JS file would get.
        outputModuleName = "kern-fs-testing"
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom sets below keeps both.
    applyDefaultHierarchyTemplate()

    sourceSets {
        // JVM and Android make FIFOs through the mkfifo command.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        // Where kotlinx-io names the temp folder: every target but Windows, whose temp folder is read in UTF-16.
        val kotlinxTempMain = create("kotlinxTempMain") {
            dependsOn(commonMain.get())
        }
        jvmAndroidMain.dependsOn(kotlinxTempMain)
        webMain.get().dependsOn(kotlinxTempMain)
        wasmWasiMain.get().dependsOn(kotlinxTempMain)

        // Linux and Apple make FIFOs through the same POSIX mkfifo.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("appleMain") { dependsOn(posixMain) }
        posixMain.dependsOn(kotlinxTempMain)

        // Linux and Apple answer a symlink loop with ELOOP and a chmod of another user's file with EPERM.
        val posixTest = create("posixTest") {
            dependsOn(nativeTest.get())
        }
        linuxTest.get().dependsOn(posixTest)
        whenPresent("appleTest") { dependsOn(posixTest) }

        // Where mkfifo makes a FIFO: Linux, Apple, and the JVM and Node through the mkfifo command. Windows has none.
        val fifoTest = create("fifoTest") {
            dependsOn(commonTest.get())
        }
        jvmTest.get().dependsOn(fifoTest)
        webTest.get().dependsOn(fifoTest)
        linuxTest.get().dependsOn(fifoTest)
        whenPresent("appleTest") { dependsOn(fifoTest) }

        commonMain.dependencies {
            // api: every helper takes a Path and fails with fs's FileError, which a test asserts on with result-test.
            api(project(":fs"))
            api(project(":path"))
            api(project(":result-test"))
            // TMPDIR read as every kern module reads the environment.
            implementation(project(":env"))
            // fs' helpers for kern's own modules are marked with text's InternalKernApi.
            implementation(project(":text"))
        }

        jvmTest.dependencies {
            // Starts a JVM of its own with a java.io.tmpdir set.
            implementation(project(":test-support"))
        }
    }
}

// Node 26.9 is the first to have node:ffi without a flag, which fs takes its locks and exact times through.
val nodeWithFfi = "26.15.0"
plugins.withType<NodeJsPlugin> { the<NodeJsEnvSpec>().version = nodeWithFfi }
plugins.withType<WasmNodeJsPlugin> { the<WasmNodeJsEnvSpec>().version = nodeWithFfi }

// The WASI tests get /tmp pre-opened, which is where TMPDIR points.
wasiTestPreopen()

// Node runs on the build host, and a Windows host has no mkfifo command to make a FIFO with.
val hostHasMkfifo = !providers.systemProperty("os.name").get().startsWith("Windows")
tasks.withType<KotlinJsTest>().configureEach {
    // A browser has no files, so every other test would fail on its scratch folder.
    if (name.endsWith("BrowserTest")) filter.includeTestsMatching("*.BrowserHelpersTest.*")
    if (!hostHasMkfifo) filter.excludeTestsMatching("com.fromwau.kern.fs.test.MkfifoTest")
    // node:ffi warns that it is experimental on first use.
    nodeJsArgs += "--disable-warning=ExperimentalWarning"
}
