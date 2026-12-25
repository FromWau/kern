import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes
import org.gradle.api.GradleException
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Project
import org.gradle.api.logging.StandardOutputListener
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.ExperimentalJsTestDsl
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinJsTargetDsl
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest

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
    kernTvosAndWatchos()
    kernWebTargets()
}

/** JS, Wasm and WASI, for the browser and Node.js: JS and Wasm tests run on both, WASI's on wasmtime. */
fun KotlinMultiplatformExtension.kernWebTargets() {
    jsAndWasm()
    wasiOnWasmtime()
}

/**
 * The browser engines `-Pkern.browsers=chromium,firefox,webkit` names for the JS and Wasm tests. None by default: each
 * is a download of several hundred megabytes.
 */
private fun Project.testBrowsers(): Set<String> =
    providers.gradleProperty("kern.browsers").orNull.orEmpty().split(',').filter(String::isNotBlank).toSet()

private fun KotlinMultiplatformExtension.jsAndWasm() {
    js { onNodeAndInBrowsers() }
    wasmJs { onNodeAndInBrowsers() }
}

@OptIn(ExperimentalJsTestDsl::class)
private fun KotlinJsTargetDsl.onNodeAndInBrowsers() {
    val browsers = project.testBrowsers()
    // By name: a `...NodeTest` drives Node.js itself, a `...BrowserTest` pins what only a browser does.
    nodejs { testRuns.getByName("test").filter { excludeTestsMatching("*BrowserTest.*") } }
    browser {
        testRuns.getByName("test").filter { excludeTestsMatching("*NodeTest.*") }
        test {
            // Declared where none is to run too: Kotlin's npm lock file holds the packages of whatever is declared.
            if (browsers.isEmpty()) chromium()
            for (browser in browsers) {
                when (browser) {
                    "chromium" -> chromium()
                    "firefox" -> firefox()
                    "webkit" -> webkit()
                    else -> error("-Pkern.browsers: no engine $browser, only chromium, firefox and webkit")
                }
            }
            // For all tests of a module together. Kotlin's default is 30 seconds, which logger takes on a busy machine.
            timeout.set(5.minutes)
            // Kotlin's default is a new folder of some 35 MB in the temp folder for each run, which nothing deletes.
            val profiles = project.layout.buildDirectory.dir("browser-data/${this@onNodeAndInBrowsers.name}")
            browserRunners.configureEach { browserDataDir.set(profiles.map { it.dir(name) }) }
        }
    }
    project.tasks.withType<KotlinJsTest>()
        .named { it == "${name}BrowserTest" }
        .configureEach { failWhereTestsDidNotLoad() }
    // They run on the module's own Node.js, which Kotlin lets only its Node.js tests wait for.
    project.tasks
        .matching { it.name.isOfBrowserTests() }
        .configureEach { dependsOn(project.tasks.named { it in nodeSetups }) }
    if (browsers.isEmpty()) {
        // Not `enabled = false`, which would take their packages out of the lock file.
        project.tasks
            .matching { it.name.isOfBrowserTests() }
            .configureEach { onlyIf("-Pkern.browsers names one") { false } }
    }
}

/**
 * Fails a browser test run whose tests did not all load. Kotlin's runner only prints that, runs those that loaded
 * before, often none, and passes.
 */
private fun KotlinJsTest.failWhereTestsDidNotLoad() {
    val unloaded = AtomicBoolean()
    doFirst {
        val listener = StandardOutputListener { if ("Failed to load Kotlin" in it) unloaded.set(true) }
        logging.addStandardOutputListener(listener)
        logging.addStandardErrorListener(listener)
    }
    doLast { if (unloaded.get()) throw GradleException("$path: tests did not load, see the error printed above") }
}

private val nodeSetups = setOf("kotlinNodeJsSetup", "kotlinWasmNodeJsSetup")

private fun String.isOfBrowserTests(): Boolean =
    startsWith("kotlinInstallPlaywright") || endsWith("BrowserTest") || startsWith("prepareWebpackBundleForKotlin")

/** kern:logger's targets on top of the kern-module convention's, which kern:logger-test shares. */
fun KotlinMultiplatformExtension.kernLoggerTargets() {
    jsAndWasm()
}

/** The Apple targets that are neither a Mac nor iOS, less [watchosDeviceArm64] where [watchosDevice] is false. */
fun KotlinMultiplatformExtension.kernTvosAndWatchos(watchosDevice: Boolean = true) {
    tvosArm64()
    tvosSimulatorArm64()
    watchosArm64()
    watchosSimulatorArm64()
    if (watchosDevice) watchosDeviceArm64()
}

/**
 * `appleDeviceMain` and `appleDeviceTest`, for what iOS, tvOS and watchOS share and macOS does not: an app there sees
 * its own container alone. Call it after `applyDefaultHierarchyTemplate()`.
 */
fun KotlinMultiplatformExtension.appleDeviceSourceSets() {
    if (!kernOptIn.apple) return
    listOf("Main", "Test").forEach { suffix ->
        // Created here rather than in whenPresent, whose callback may not add a source set.
        val appleDevice = sourceSets.create("appleDevice$suffix")
        sourceSets.whenPresent("apple$suffix") { appleDevice.dependsOn(this) }
        listOf("ios", "tvos", "watchos").forEach { system ->
            sourceSets.whenPresent("$system$suffix") { dependsOn(appleDevice) }
        }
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
