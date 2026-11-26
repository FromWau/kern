import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

plugins {
    id("kern-module")
}

description = "Environment variables for Kotlin Multiplatform: read one by name or all of them, on every target, " +
    "through an interface a test can replace."

kotlin {
    kernAllTargets()

    // The tests run on the host JVM against android.jar too, where Os is a stub, so its System.getenv fallback runs.
    (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
        withHostTest {}
    }

    compilerOptions {
        // SystemVariables is an expect object, which Kotlin still marks as Beta.
        freeCompilerArgs.add("-Xexpect-actual-classes")
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    sourceSets {
        commonMain.dependencies {
            // Which OS this is, the JVM's user and Node, answered once for every kern module.
            implementation(project(":host"))
            // Values decoded as every kern module decodes text.
            implementation(project(":text"))
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
        }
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
    environment("KERN_ENV_PROBE", probe)
    environment("KERN_ENV_EQ", withEquals)
}
