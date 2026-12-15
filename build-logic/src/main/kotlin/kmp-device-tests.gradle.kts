import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

plugins {
    id("kmp-test-names")
}

// Runs a KMP module's commonTest on a real Android runtime: a headless emulator Gradle Managed Devices downloads,
// boots and shuts down itself. By hand, not by check, since it needs KVM and minutes:
//
//     ./gradlew :module:atdApi30AndroidDeviceTest -PkmpDeviceTests=true
//
// Each expect declared in commonTest needs an actual in src/androidDeviceTest. Settings, as Gradle properties:
// kmpDeviceTests.apiLevel (30), kmpDeviceTests.device ("Pixel 6"), kmpDeviceTests.imageSource ("aosp-atd"),
// kmpDeviceTests.runner ("androidx.test:runner:1.7.0"), kmpDeviceTests.runnerClass
// ("androidx.test.runner.AndroidJUnitRunner"; a module's own gradle.properties can name a subclass).

/** DEX 040, the first that allows a space in a name, as a backtick test name holds; it came with API 30. */
val spacedNamesApi = 30

fun setting(name: String, default: String): String = findProperty("kmpDeviceTests.$name")?.toString() ?: default

val deviceApi = setting("apiLevel", "30").toInt()
val deviceRun = findProperty("kmpDeviceTests")?.toString()?.toBooleanStrict() ?: false

pluginManager.withPlugin("com.android.kotlin.multiplatform.library") {
    val kotlin = extensions.getByType<KotlinMultiplatformExtension>()
    (kotlin as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = setting("runnerClass", "androidx.test.runner.AndroidJUnitRunner")
            managedDevices.localDevices.create("atdApi$deviceApi") {
                device = setting("device", "Pixel 6")
                sdkVersion = deviceApi
                systemImageSource = setting("imageSource", "aosp-atd")
            }
        }
        // Only for a device run: the test APK shares the library's minSdk, and D8 refuses spaced names below 30.
        if (deviceRun) minSdk = maxOf(minSdk ?: 0, spacedNamesApi)
    }
    kotlin.sourceSets.matching { it.name == "androidDeviceTest" }.configureEach {
        dependencies { implementation(setting("runner", "androidx.test:runner:1.7.0")) }
    }
}
