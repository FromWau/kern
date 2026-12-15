import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension

// Builds each C file in src/androidMain/c into a JNI library, lib<file name>.so, that the module's AAR ships for every
// ABI in AndroidAbi, and each in src/androidDeviceTest/c into one the device test APK holds. The multiplatform Android
// DSL has no externalNativeBuild, so the NDK's clang runs directly: the NDK the catalog's `android-ndk` names, which
// must be installed under the SDK.

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

fun catalogVersion(alias: String): String = libs.findVersion(alias).get().requiredVersion

pluginManager.withPlugin("com.android.kotlin.multiplatform.library") {
    val androidComponents = extensions.getByType<KotlinMultiplatformAndroidComponentsExtension>()
    val ndkVersion = catalogVersion("android-ndk")

    fun jniLibraries(sourceSet: String) = tasks.register<JniLibraries>("${sourceSet}JniLibraries") {
        sources.from(fileTree("src/$sourceSet/c") { include("*.c") })
        this.ndkVersion = ndkVersion
        clang = androidComponents.sdkComponents.sdkDirectory.map { it.file("ndk/$ndkVersion/${ndkClang()}") }
        // The catalog's, not the target's: a device run raises the target's for the test APK alone.
        minSdk = catalogVersion("android-minSdk").toInt()
        output = layout.buildDirectory.dir("generated/jniLibs/$sourceSet")
    }

    val main = jniLibraries("androidMain")
    val deviceTest = jniLibraries("androidDeviceTest")
    androidComponents.onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(main, JniLibraries::output)
        variant.deviceTests.values.forEach { test ->
            test.sources.jniLibs?.addGeneratedSourceDirectory(deviceTest, JniLibraries::output)
        }
    }
}
