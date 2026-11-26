import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.targets.js.EnvSpec

// The Android namespace and framework name are derived from the Gradle project name, like the coordinates
// kern-publish sets, so a new module declares none of them. The one thing it must set is `description`.

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

// A module only kern's own tests use, such as test-support, sets `kern.publish=false` in its own gradle.properties.
if (findProperty("kern.publish")?.toString()?.toBooleanStrict() ?: true) {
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

// A module whose C code needs a Mac to compile sets `kern.appleTargets=false` in its own gradle.properties.
val appleTargets = findProperty("kern.appleTargets")?.toString()?.toBooleanStrict() ?: true

// A module with no Android or Windows implementation sets `kern.androidTarget=false` or `kern.mingwTarget=false`.
val androidTarget = findProperty("kern.androidTarget")?.toString()?.toBooleanStrict() ?: true
val mingwTarget = findProperty("kern.mingwTarget")?.toString()?.toBooleanStrict() ?: true

// Applied by hand: with the plugin present and no android target configured, AGP fails the module's configuration.
if (androidTarget) {
    pluginManager.apply("com.android.kotlin.multiplatform.library")
}

kotlin {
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
    linuxX64()
    if (mingwTarget) {
        mingwX64()
    }

    if (appleTargets) {
        listOf(
            macosArm64(),
            iosArm64(),
            iosSimulatorArm64(),
        ).forEach { appleTarget ->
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

// Tests reach native code through the FFM API, which the JDK warns about on every run unless it is enabled.
tasks.withType<Test>().configureEach { jvmArgs("--enable-native-access=ALL-UNNAMED") }

// The Kotlin plugin adds its own repositories for Node.js, Yarn and Binaryen, which settings.gradle.kts forbids and
// declares itself instead.
// Every EnvSpec loses its download URL, so D8, Wasmtime and Swc need their repository added to settings before use.
gradle.projectsEvaluated {
    listOf(project, rootProject).forEach { owner ->
        owner.extensions.extensionsSchema
            .filter { EnvSpec::class.java.isAssignableFrom(it.publicType.concreteClass) }
            .forEach { (owner.extensions.getByName(it.name) as EnvSpec<*>).downloadBaseUrl.set(null as String?) }
    }
}
