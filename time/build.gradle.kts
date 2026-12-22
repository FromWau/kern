plugins {
    id("kern-module")
    id("kmp-device-tests")
}

description = "A time zone by name that answers alike on every Kotlin Multiplatform target, from the IANA time zone " +
    "database kotlinx-datetime-zoneinfo bundles."

kotlin {
    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf under
    // it. Re-applying it before the custom sets below keeps both.
    applyDefaultHierarchyTemplate()

    kernAllTargets()

    sourceSets {
        commonMain.dependencies {
            // api: timeZoneOf returns a Result, and a zone answers in kotlinx-datetime's types.
            api(project(":result"))
            api(libs.kotlinx.datetime)
            implementation(kotlinxDatetimeZoneinfo())
        }
    }
}
