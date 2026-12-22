plugins {
    id("kern-module")
    id("kmp-device-tests")
}

description = "A time zone by name that answers alike on every Kotlin Multiplatform target, from the IANA time zone " +
    "database kotlinx-datetime-zoneinfo bundles."

kotlin {
    // Adding dependsOn edges by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    kernAllTargets()

    sourceSets {
        commonMain.dependencies {
            // api: the functions return a Result of kotlinx-datetime's TimeZone, and a caller lists the bundled zones.
            api(project(":result"))
            api(libs.kotlinx.datetime)
            api(kotlinxDatetimeZoneinfo())
        }
        commonTest.dependencies {
            implementation(project(":fuzzy"))
        }

        // Every target but the web, where kotlinx-datetime names the current zone without a trap.
        val outsideWebMain = create("outsideWebMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(outsideWebMain)
        androidMain.get().dependsOn(outsideWebMain)
        nativeMain.get().dependsOn(outsideWebMain)
        wasmWasiMain.get().dependsOn(outsideWebMain)
    }
}
