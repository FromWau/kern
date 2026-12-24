import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

plugins {
    id("kern-module")
    id("kmp-device-tests")
    id("kmp-android-jni")
}

description = "Environment variables for Kotlin Multiplatform: read one by name or all of them, on every target, " +
    "through an interface a test can replace."

kotlin {
    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf under
    // it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    kernAllTargets()

    // The tests run on the host JVM against android.jar too, where Os is a stub, so its System.getenv fallback runs.
    (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
        withHostTest {}
        // R8 in an app would rename the class and methods its JNI library finds by name.
        optimization {
            consumerKeepRules.publish = true
            consumerKeepRules.file("consumer-rules.pro")
        }
    }

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    sourceSets {
        commonMain.dependencies {
            // api: WorkingDirectoryError.Refused carries host's SystemCause. Which OS this is, the JVM's user and Node,
            // answered once for every kern module.
            api(project(":host"))
            // api: workingDirectory returns a Result of a kern Path.
            api(project(":path"))
            api(project(":result"))
            // A name checked for lone surrogates as every kern module checks text.
            implementation(project(":text"))
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
        }

        // The JVM and Android both read the working directory through java.nio.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        // Every native target but Windows asks getcwd; Windows has its own call.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("appleMain") { dependsOn(posixMain) }
    }
}

// ASCII: Gradle hands a test process its variables in its own locale, which may not be UTF-8.
val probe = "kern env probe"
// A value holding "=", which a name holding "=" must not reach.
val withEquals = "B=c"
tasks.withType<Test>().configureEach {
    environment("KERN_ENV_PROBE", probe)
    environment("KERN_ENV_EQ", withEquals)
}
tasks.withType<KotlinNativeTest>().configureEach {
    environment("KERN_ENV_PROBE", probe)
    environment("KERN_ENV_EQ", withEquals)
}
// An Apple simulator's simctl spawn hands the test only variables named with this prefix, and drops the prefix.
tasks.withType<KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_KERN_ENV_PROBE", probe)
    environment("SIMCTL_CHILD_KERN_ENV_EQ", withEquals)
}
tasks.withType<KotlinJsTest>().configureEach {
    // A browser has no environment to set them in; VariablesBrowserTest pins that.
    if (name.endsWith("BrowserTest")) filter.excludeTestsMatching("*.a variable this process started with is read*")
    environment("KERN_ENV_PROBE", probe)
    environment("KERN_ENV_EQ", withEquals)
}
