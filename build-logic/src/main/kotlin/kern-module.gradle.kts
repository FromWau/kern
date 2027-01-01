import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import java.time.Duration
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeHostTest
import org.jetbrains.kotlin.gradle.targets.js.EnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.wasmtime.WasmtimeEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.wasmtime.WasmtimePlugin
import org.jetbrains.kotlin.konan.target.KonanTarget

// The Android namespace and framework name are derived from the Gradle project name, like the coordinates
// kern-publish sets, so a new module declares none of them. The one thing it must set is `description`.

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("kmp-test-names")
    id("kmp-remote-tests")
}

fun flag(
    property: String,
    default: Boolean,
): Boolean = findProperty(property)?.toString()?.toBooleanStrict() ?: default

// A module only kern's own tests use, such as test-support, sets `kern.publish=false` in its own gradle.properties.
if (flag("kern.publish", default = true)) {
    pluginManager.apply("kern-publish")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

fun catalogVersion(alias: String): String = libs.findVersion(alias).get().requiredVersion

val buildJdk = catalogVersion("jdk-build").toInt()
val targetJdk = catalogVersion("jdk-target").toInt()

// A module that needs a newer JDK API on the JVM sets `kern.jvmTarget=N` in its own gradle.properties; its JVM
// consumers then need JDK N too, and its JVM tests run on N.
val jvmTargetJdk = findProperty("kern.jvmTarget")?.toString()?.toInt() ?: targetJdk
val moduleName = project.name

// A module name may hold a hyphen, as `result-test` does, which neither a namespace nor a framework name may.
val namespaceName = moduleName.replace('-', '.')
val frameworkName = moduleName.split('-').joinToString("") { part -> part.replaceFirstChar { it.uppercase() } }

val optIn = KernOptIn(
    apple = flag("kern.appleTargets", default = false),
    mingw = flag("kern.mingwTarget", default = false),
    linuxArm64 = flag("kern.linuxArm64Target", default = false),
)

// A module with no Android implementation sets `kern.androidTarget=false`.
val androidTarget = flag("kern.androidTarget", default = true)

// A module with code for the JVM and Android alone sets `kern.linuxTarget=false`: an empty linuxX64 target makes no
// klib, which its publication would still name.
val linuxTarget = flag("kern.linuxTarget", default = true)

// A module whose code is wrong on iOS sets `kern.iosTargets=false`, which leaves tvOS and watchOS out with it, and
// still builds macOS where Apple is opted in.
val iosTargets = flag("kern.iosTargets", default = true)

// A module whose dependency has no watchosDeviceArm64, the 64-bit watch, sets `kern.watchosDeviceTarget=false`.
val watchosDeviceTarget = flag("kern.watchosDeviceTarget", default = true)

// A module whose dependency has neither tvOS nor watchOS, as Compose's UI, sets `kern.tvosAndWatchosTargets=false`.
val tvosAndWatchosTargets = flag("kern.tvosAndWatchosTargets", default = true)

// A module with no Windows or no Apple code sets these to false. Their own names, as a `-P` switching the group on
// for the whole build would win over a module's `kern.mingwTarget=false`.
val mingwSupported = flag("kern.mingwSupported", default = true)
val appleSupported = flag("kern.appleSupported", default = true)

// Applied by hand: with the plugin present and no android target configured, AGP fails the module's configuration.
if (androidTarget) {
    pluginManager.apply("com.android.kotlin.multiplatform.library")
}

kotlin {
    (this as ExtensionAware).extensions.add(KernOptIn::class.java, "kernOptIn", optIn)
    explicitApi()

    compilerOptions {
        // Every non-Unit return in kern, tests included, is must-use, so a dropped Result warns here and for consumers.
        freeCompilerArgs.add("-Xreturn-value-checker=full")
    }

    jvmToolchain(buildJdk)

    if (androidTarget) {
        // The plugin is applied by hand, so Gradle generates no `android` accessor for it.
        (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
            compileSdk = catalogVersion("android-compileSdk").toInt()
            minSdk = catalogVersion("android-minSdk").toInt()
            namespace = "com.fromwau.kern.$namespaceName"
            compilerOptions {
                jvmTarget = JvmTarget.fromTarget(targetJdk.toString())
            }
        }
        // After the minSdk above, which a device run raises.
        pluginManager.apply("kmp-device-tests")
    }

    jvm {
        compilerOptions {
            // Set explicitly: the toolchain would make it the build JDK's, which -Xjdk-release refuses.
            jvmTarget = JvmTarget.fromTarget(jvmTargetJdk.toString())
            // Fails the build on a JDK API newer than the target, which would otherwise reach a consumer as a
            // NoSuchMethodError.
            freeCompilerArgs.add("-Xjdk-release=$jvmTargetJdk")
        }
        // The Kotlin plugin leaves this attribute unset for a multiplatform jvm() target.
        attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, jvmTargetJdk)
    }
    if (linuxTarget) {
        linuxX64()
        // CI tests linuxArm64 on an arm64 runner, so a module with Linux code builds it where opted in.
        if (optIn.linuxArm64) linuxArm64()
    }
    if (optIn.mingw && mingwSupported) {
        mingwX64()
    }

    if (optIn.apple && appleSupported) {
        val ios = if (iosTargets) listOf(iosArm64(), iosSimulatorArm64()) else emptyList()
        if (iosTargets && tvosAndWatchosTargets) kernTvosAndWatchos(watchosDeviceTarget)
        (listOf(macosArm64()) + ios).forEach { appleTarget ->
            appleTarget.binaries.framework {
                baseName = "Kern$frameworkName"
                isStatic = true
            }
        }
    }

    sourceSets {
        commonTest.dependencies {
            implementation(libs.findLibrary("kotlin-test").get())
        }
    }
}

val jvmTestOnTarget = tasks.register<Test>("jvmTestOnTarget") {
    description = "Runs the JVM tests on JDK $jvmTargetJdk, the oldest a consumer may run."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    val jvmTest = tasks.named<Test>("jvmTest")
    testClassesDirs = files(jvmTest.map { it.testClassesDirs })
    classpath = files(jvmTest.map { it.classpath })
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(jvmTargetJdk) }
}
tasks.named("check") { dependsOn(jvmTestOnTarget) }

// CI's newest-JDK job sets `kern.testJdk=N`: jvmTest then runs on JDK N, while the build and its bytecode stay as they
// are. A JDK N that is not installed fails the build.
findProperty("kern.testJdk")?.toString()?.toInt()?.let { testJdk ->
    tasks.named<Test>("jvmTest") {
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(testJdk) }
        // The test JVM itself prints the version it runs on.
        jvmArgs("-showversion")
    }
}

// No Android test task compiles a module's Android main code, so check would miss an error found only there.
if (androidTarget) {
    tasks.named("check") { dependsOn("compileAndroidMain") }
}

// Kotlin/Native runs no linuxArm64 test on an x86-64 host. With qemu-user-binfmt installed the kernel runs ARM64
// binaries through qemu, so this is an ordinary native test task, the glibc Kotlin/Native links against loaded from
// its own sysroot. A child the tests start from an ARM64 binary inherits that and runs the same way.
// Only where linuxArm64 is opted in: a pure module builds it by default, and linuxX64's tests already cover its
// Kotlin/Native code, which qemu could not prove more reliably.
val konanHome = providers.environmentVariable("KONAN_DATA_DIR").orNull?.let(::File)
    ?: File(System.getProperty("user.home"), ".konan")
kotlin.targets.withType<KotlinNativeTarget>()
    .matching { optIn.linuxArm64 && it.konanTarget == KonanTarget.LINUX_ARM64 }
    .configureEach {
        val binary = binaries.getTest(NativeBuildType.DEBUG)
        val run = tasks.register<KotlinNativeHostTest>("linuxArm64Test") {
            description = "Runs the linuxArm64 tests through qemu-user's binfmt registration."
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            targetName = "linuxArm64"
            executable(binary.linkTaskProvider.map { binary.outputFile })
            onlyIf("the module has tests") { binary.outputFile.exists() }
            val toolchain = File(konanHome, "dependencies")
                .listFiles { file -> file.name.startsWith("aarch64-unknown-linux-gnu-gcc") }
                ?.singleOrNull()
            if (toolchain != null) {
                environment("QEMU_LD_PREFIX", File(toolchain, "aarch64-unknown-linux-gnu/sysroot").path)
            }
            binaryResultsDirectory.set(layout.buildDirectory.dir("test-results/linuxArm64Test/binary"))
            reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/linuxArm64Test"))
            reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/linuxArm64Test"))
        }
        tasks.named("allTests") { dependsOn(run) }
        tasks.named("check") { dependsOn(run) }
    }

@OptIn(ExperimentalWasmDsl::class)
plugins.withType<WasmtimePlugin> { the<WasmtimeEnvSpec>().version.set(catalogVersion("wasmtime")) }

// Tests reach native code through the FFM API, which the JDK warns about on every run unless it is enabled.
tasks.withType<Test>().configureEach { jvmArgs("--enable-native-access=ALL-UNNAMED") }

// A hung test fails its own task, so --continue runs the rest, instead of holding a CI job until the job is cancelled.
// The slowest test task takes about a minute here.
tasks.withType<AbstractTestTask>().configureEach { timeout = Duration.ofMinutes(30) }

// The Kotlin plugin adds its own repositories for Node.js, Yarn, Binaryen and wasmtime, which settings.gradle.kts
// forbids and declares itself instead.
// Every EnvSpec loses its download URL, so D8 and Swc need their repository added to settings before use.
gradle.projectsEvaluated {
    listOf(project, rootProject).forEach { owner ->
        owner.extensions.extensionsSchema
            .filter { EnvSpec::class.java.isAssignableFrom(it.publicType.concreteClass) }
            .forEach { (owner.extensions.getByName(it.name) as EnvSpec<*>).downloadBaseUrl.set(null as String?) }
    }
}
