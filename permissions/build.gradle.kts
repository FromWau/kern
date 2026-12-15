import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget

plugins {
    id("kern-module")
}

description = "Runtime permissions for Kotlin Multiplatform: whether the app holds a grant, how it changes " +
    "(grants), and asking the user for it through Android's dialog, or elsewhere through the app's own prompt with " +
    "the answers remembered, with a permission not granted as a typed error instead of a throw."

kotlin {
    // The request queue and the grant rules run as unit tests on the host JVM.
    (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
        withHostTest {}
    }

    compilerOptions {
        // SystemPermissions is an expect class, which Kotlin still marks as Beta.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    sourceSets {
        // Every target but Android: the desktops, where the app's own prompt asks and a file in its config folder
        // remembers the answers. No iOS target is built (gradle.properties), as iOS has its own dialog.
        val jvmNativeMain = create("jvmNativeMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmNativeMain)
        nativeMain.get().dependsOn(jvmNativeMain)

        val jvmNativeTest = create("jvmNativeTest") {
            dependsOn(commonTest.get())
        }
        jvmTest.get().dependsOn(jvmNativeTest)
        nativeTest.get().dependsOn(jvmNativeTest)

        commonMain.dependencies {
            // api: request answers a Result, and NotGranted is a ResultError.
            api(project(":result"))
            // api: grants returns a Flow.
            api(libs.kotlinx.coroutines.core)
            // The lock the one queue of asks takes.
            implementation(libs.kotlinx.atomicfu)
        }

        jvmNativeMain.dependencies {
            // api: the desktop SystemPermissions takes AppDirs, and forget answers a FileError.
            api(project(":dirs"))
            api(project(":fs"))
            api(project(":path"))
            implementation(libs.kotlinx.serialization.json)
        }

        jvmNativeTest.dependencies {
            implementation(project(":fs-test"))
        }

        androidMain.dependencies {
            // api: attach takes a ComponentActivity.
            api(libs.androidx.activity)
        }

        commonTest.dependencies {
            implementation(project(":permissions-test"))
            implementation(project(":result-test"))
            implementation(project(":test-support"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
