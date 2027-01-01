import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest

plugins {
    id("kern-module")
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

description = "A crash screen for Compose Multiplatform apps: the report of a crash, with the app's last log lines."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
        // CrashScreens is an expect class, which Kotlin still marks as Beta.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    // Declaring a source set by hand switches the default hierarchy off; re-applying it keeps appleMain and webMain.
    applyDefaultHierarchyTemplate()

    // js and wasmJs. With the JVM, Android, macosArm64 and iOS these are all the targets Compose has a UI for: it has
    // none for wasmWasi, nor for the native targets gradle.properties leaves out.
    kernLoggerTargets()

    sourceSets {
        // Every target with files to save a report in: all but the web.
        val fileMain = create("fileMain") {
            dependsOn(commonMain.get())
        }
        whenPresent("appleMain") { dependsOn(fileMain) }

        // The JVM and Android read a stack trace frame by frame the same way.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(fileMain)
        }
        listOf(jvmMain, androidMain).forEach { it.get().dependsOn(jvmAndroidMain) }

        commonMain.dependencies {
            // api: RecentLog is a LogSink, CrashApp takes an AppId, and install answers a Result.
            api(project(":logger"))
            api(project(":dirs"))
            api(project(":result"))
            // api: CrashScreen is a composable that takes a Modifier.
            api(libs.compose.runtime)
            api(libs.compose.ui)

            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            // Whether JavaScript runs on Node.js, where there is no page to show a report on.
            implementation(project(":host"))
            // A trace cut by its UTF-8 size, as every kern module counts it.
            implementation(project(":text"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }

        fileMain.dependencies {
            implementation(project(":fs"))
        }

        androidMain.dependencies {
            // api: the activity that shows the report is a ComponentActivity.
            api(libs.androidx.activity)
            implementation(libs.androidx.activity.compose)
        }

        commonTest.dependencies {
            implementation(project(":result-test"))
            implementation(project(":test-support"))
            implementation(libs.kotlinx.coroutines.test)
        }

        jvmTest.dependencies {
            implementation(project(":fs-test"))
            implementation(libs.compose.ui.test)
            // Skia's native library for this machine. Only for the tests: an app brings the one of its own platform.
            implementation(compose.desktop.currentOs)
        }

        // macosTest and iosTest get it from here.
        whenPresent("appleTest") {
            dependencies { implementation(project(":fs-test")) }
        }

        whenPresent("androidDeviceTest") {
            dependencies {
                implementation(project(":fs-test"))
                implementation(libs.compose.ui.test.junit4)
                // The empty activity a test of a composable alone runs in.
                implementation(libs.androidx.compose.ui.test.manifest)
                implementation(libs.androidx.test.core)
                // Sees the crash screen in its own process, which Compose's test rule cannot reach.
                implementation(libs.androidx.test.uiautomator)
            }
        }
    }
}

// A test must not reach the display or the clipboard of whoever runs it. The JVMs that tests start do not inherit this.
tasks.withType<Test>().configureEach {
    systemProperty("java.awt.headless", "true")
}

// Compose refuses browser tests without `binaries.executable()`, as Karma bundles them by webpack only then. Kotlin's
// Playwright runner, which kern uses, always does.
tasks.named { it.startsWith("checkComposeUiTestConfigurationFor") }.configureEach { enabled = false }

// For these tests alone: a program on Node.js cannot load this module, as Compose's Skia ends it at start. What Skia
// misses there is preloaded here, so the tests pass where an app's program would end.
tasks.withType<KotlinJsTest>().named { it.endsWith("NodeTest") }.configureEach {
    val skiaOnNode = layout.projectDirectory.file("src/webTest/node/skiaOnNode.mjs").asFile
    inputs.file(skiaOnNode).withPropertyName("skiaOnNode").withPathSensitivity(PathSensitivity.RELATIVE)
    nodeJsArgs += "--import=${skiaOnNode.toURI()}"
}

// The module has no Compose resources, and Compose 1.12.0 leaves this task's folder unset for the device tests of AGP's
// multiplatform library, which fails them.
tasks.named { it == "copyAndroidDeviceTestComposeResourcesToAndroidAssets" }.configureEach { enabled = false }
