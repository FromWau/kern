plugins {
    id("kern-module")
}

description = "A time zone by name that answers alike on every Kotlin Multiplatform target, from the IANA time zone " +
    "database kotlinx-datetime-zoneinfo bundles, and the zone the system is set to."

kotlin {
    // Adding dependsOn edges by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    kernWebTargets()

    sourceSets {
        commonMain.dependencies {
            // api: timeZoneOf returns a Result of kotlinx-datetime's TimeZone, and a caller lists the bundled zones.
            api(project(":result"))
            api(libs.kotlinx.datetime)
            api(kotlinxDatetimeZoneinfo())
        }

        // The JVM and Android both ask java.util.TimeZone.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        // Linux, Apple and WASI read TZ.
        val zoneVariableMain = create("zoneVariableMain") {
            dependsOn(commonMain.get())
            dependencies {
                implementation(project(":env"))
            }
        }
        wasmWasiMain.get().dependsOn(zoneVariableMain)

        // Linux and Apple ask the C library's clock too; Windows has its own calls.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
            dependsOn(zoneVariableMain)
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("appleMain") { dependsOn(posixMain) }
    }
}
