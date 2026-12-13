import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins {
    id("kern-module")
}

description = "A time zone by name that answers alike on every Kotlin Multiplatform target, from each host's own " +
    "time zone database."

kotlin {
    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf under
    // it. Re-applying it before the custom sets below keeps both.
    applyDefaultHierarchyTemplate()

    // Every target host builds, whose NativeUnavailable names why a zone is unsupported.
    kernAllTargets()

    // Windows' ICU is called from C, src/nativeInterop/cinterop/icu.def, which loads icu.dll when it is first asked.
    targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family == Family.MINGW }
        .configureEach { compilations.getByName("main").cinterops.create("icu") }

    sourceSets {
        // The JVM, Android and native but Windows, where kotlinx-datetime reads the host's database itself.
        val kotlinxDataMain = create("kotlinxDataMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(kotlinxDataMain)
        androidMain.get().dependsOn(kotlinxDataMain)
        // Not mingwX64: kotlinx-datetime reads Windows' registry, which has no zone history before 1970, so mingwMain
        // asks the system's ICU.
        targets.withType<KotlinNativeTarget>()
            .matching { it.konanTarget.family != Family.MINGW }
            .configureEach { compilations.getByName("main").defaultSourceSet.dependsOn(kotlinxDataMain) }

        // Every target with a time zone database, which WASI lacks.
        val regionTest = create("regionTest") {
            dependsOn(commonTest.get())
        }
        listOf(jvmTest, nativeTest, webTest).forEach { it.get().dependsOn(regionTest) }

        commonMain.dependencies {
            // api: TimeZoneError.Unsupported carries host's NativeUnavailable, timeZoneOf returns a Result, and a
            // zone answers in kotlinx-datetime's types.
            api(project(":host"))
            api(project(":result"))
            api(libs.kotlinx.datetime)
        }
    }
}
