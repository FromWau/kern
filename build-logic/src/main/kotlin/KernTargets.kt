import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.plugins.ExtensionAware
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet

/**
 * Every target, for a module with no platform code of its own: its common code behaves alike on every target of one
 * compiler backend, and each backend's tests run here, the JVM's, linuxX64's for all of Kotlin/Native, Node's for JS
 * and Wasm, and wasmtime's for WASI.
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
    kernWebTargets()
}

/** JS, Wasm and WASI, for the browser and Node.js: JS and Wasm tests run on Node.js, WASI's on wasmtime. */
fun KotlinMultiplatformExtension.kernWebTargets() {
    jsAndWasm()
    wasiOnWasmtime()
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
 * command-line program may run on, the web on Node.js among them.
 */
fun KotlinMultiplatformExtension.kernTerminalTargets() {
    kernWebTargets()
}

/**
 * Every target on top of the kern-module convention's, for the modules the others build on, such as kern:host and
 * kern:env. The web always, as kern:terminal builds it; tvOS and watchOS where opted in.
 */
fun KotlinMultiplatformExtension.kernAllTargets() {
    kernWebTargets()
    if (kernOptIn.apple) {
        tvosArm64()
        tvosSimulatorArm64()
        watchosArm64()
        watchosSimulatorArm64()
        watchosDeviceArm64()
    }
}

/**
 * The targets a module builds beyond those it always builds, each off unless a property turns it on. CI turns each on
 * in the job that runs or links its tests, and a release publishes them all. A module on [kernEveryTarget] builds and
 * publishes every target without them.
 */
class KernOptIn(
    /** `kern.appleTargets`: macOS, iOS, tvOS and watchOS. */
    val apple: Boolean,
    /** `kern.mingwTarget`: Windows native. */
    val mingw: Boolean,
    /** `kern.linuxArm64Target`: linuxArm64, for every module that builds linuxX64. */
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

/**
 * Names the host's OS to the tests, as Gradle's `os.name`: a WASI runtime hides it, and file systems differ by host.
 */
private const val WASI_HOST = "KERN_WASI_HOST"

/** WASI on wasmtime, whose test run sees the environment Gradle runs in and [WASI_HOST]. */
@OptIn(ExperimentalWasmDsl::class)
private fun KotlinMultiplatformExtension.wasiOnWasmtime() {
    wasmWasi {
        wasmtime {
            testTask {
                wasmtimeArgs.addAll("-S", "inherit-env")
                environment(WASI_HOST, System.getProperty("os.name"))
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
