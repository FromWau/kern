import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.plugins.ExtensionAware
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet

/**
 * Every target, for a module with no platform code of its own: its common code behaves alike on every target of one
 * compiler backend, and each backend's tests run here, the JVM's, linuxX64's for all of Kotlin/Native, and Node's for
 * JS and Wasm.
 */
fun KotlinMultiplatformExtension.kernEveryTarget() {
    linuxArm64()
    mingwX64()
    macosArm64()
    iosArm64()
    iosSimulatorArm64()
    tvosArm64()
    tvosSimulatorArm64()
    watchosArm64()
    watchosSimulatorArm64()
    watchosDeviceArm64()
    androidNativeArm64()
    androidNativeX64()
    androidNativeArm32()
    androidNativeX86()
    kernWebTargets()
}

/** JS, Wasm and WASI, for the browser and Node.js, their tests run on Node.js, WASI's also on wasmtime. */
fun KotlinMultiplatformExtension.kernWebTargets() {
    jsAndWasm()
    wasiOnNodeAndWasmtime()
}

private fun KotlinMultiplatformExtension.jsAndWasm() {
    // Tests run on Node.js only: the browser targets share every line of web code with it, and a browser test
    // task needs a browser installed.
    js {
        browser { testTask { enabled = false } }
        nodejs()
    }
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser { testTask { enabled = false } }
        nodejs()
    }
}

/** kern:logger's targets on top of the kern-module convention's, which kern:logger-test shares. */
fun KotlinMultiplatformExtension.kernLoggerTargets() {
    jsAndWasm()
}

/**
 * kern:terminal's targets on top of the kern-module convention's, which kern:terminal-test shares: every target a
 * command-line program may run on, the web on Node.js among them, Android's NDK ones where opted in.
 */
fun KotlinMultiplatformExtension.kernTerminalTargets() {
    kernLinuxArm64()
    kernWebTargets()
    kernAndroidNativeTargets()
}

/**
 * Every target on top of the kern-module convention's, for the modules the others build on: kern:host, kern:env,
 * kern:env-test and kern:test-support. The web always, as kern:terminal builds it; Android's NDK, tvOS and watchOS
 * where opted in.
 */
fun KotlinMultiplatformExtension.kernAllTargets() {
    kernLinuxArm64()
    kernWebTargets()
    kernAndroidNativeTargets()
    if (kernOptIn.apple) {
        tvosArm64()
        tvosSimulatorArm64()
        watchosArm64()
        watchosSimulatorArm64()
        watchosDeviceArm64()
    }
}

/** linuxArm64 where opted in, its tests then run under qemu-user by the kern-module convention. */
fun KotlinMultiplatformExtension.kernLinuxArm64() {
    if (kernOptIn.linuxArm64) linuxArm64()
}

private fun KotlinMultiplatformExtension.kernAndroidNativeTargets() {
    if (!kernOptIn.androidNative) return
    androidNativeArm64()
    androidNativeX64()
    androidNativeArm32()
    androidNativeX86()
}

/**
 * The targets a module builds beyond those it always builds, each off unless a property turns it on. CI turns on all
 * but [androidNative] for its tests, and a release publishes what CI tests.
 */
class KernOptIn(
    /** `kern.appleTargets`: macOS, iOS, tvOS and watchOS. */
    val apple: Boolean,
    /** `kern.mingwTarget`: Windows native. */
    val mingw: Boolean,
    /** `kern.androidNativeTargets`: the four Android NDK targets. */
    val androidNative: Boolean,
    /** `kern.linuxArm64Target`: linuxArm64, whose tests qemu-user runs but cannot vouch for threads and signals. */
    val linuxArm64: Boolean,
)

/** The [KernOptIn] the kern-module convention read for this module. */
val KotlinMultiplatformExtension.kernOptIn: KernOptIn
    get() = (this as ExtensionAware).extensions.getByType(KernOptIn::class.java)

/**
 * Configures the source set [name] once a target creates it, so a module can wire a source set whose targets are off
 * without creating it unused.
 */
fun NamedDomainObjectContainer<KotlinSourceSet>.whenPresent(
    name: String,
    configure: KotlinSourceSet.() -> Unit,
) = matching { it.name == name }.configureEach(configure)

/** Names the WASI runtime to the tests, whose answers differ by runtime where preview1 leaves a call open. */
private const val WASI_RUNTIME = "KERN_WASI_RUNTIME"

/**
 * WASI on Node.js, whose test run silences every Node `ExperimentalWarning`, WASI's own among them, and on wasmtime.
 * Each test run sees the environment Gradle runs in, and [WASI_RUNTIME].
 */
@OptIn(ExperimentalWasmDsl::class)
private fun KotlinMultiplatformExtension.wasiOnNodeAndWasmtime() {
    wasmWasi {
        nodejs {
            testTask {
                nodeJsArgs += "--disable-warning=ExperimentalWarning"
                environment(WASI_RUNTIME, "node")
            }
        }
        wasmtime {
            testTask {
                // wasmtime 46.0.1's default copying collector corrupts its heap on fs's tests (invalid VMGcKind).
                wasmtimeArgs.addAll("-S", "inherit-env", "-C", "collector=drc")
                environment(WASI_RUNTIME, "wasmtime")
            }
        }
    }
}

/**
 * The `threadedTest` source set the JVM and native tests share, for tests that run on the JVM and native, such as one
 * that runs work on several threads at once, which the one JS and Wasm thread cannot. Call it after the targets, once
 * the default hierarchy is applied.
 */
fun KotlinMultiplatformExtension.kernThreadedTest(): KotlinSourceSet {
    val threadedTest = sourceSets.create("threadedTest") { dependsOn(sourceSets.getByName("commonTest")) }
    sourceSets.getByName("jvmTest").dependsOn(threadedTest)
    sourceSets.getByName("nativeTest").dependsOn(threadedTest)
    return threadedTest
}
