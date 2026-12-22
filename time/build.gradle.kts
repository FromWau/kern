plugins {
    id("kern-module")
    id("kmp-device-tests")
}

description = "A time zone by name that answers alike on every Kotlin Multiplatform target, from the IANA time zone " +
    "database kotlinx-datetime-zoneinfo bundles, and the zone the system is set to."

kotlin {
    // Adding dependsOn edges by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    kernAllTargets()

    sourceSets {
        commonMain.dependencies {
            // api: timeZoneOf returns a Result of kotlinx-datetime's TimeZone, and a caller lists the bundled zones.
            api(project(":result"))
            api(libs.kotlinx.datetime)
            api(kotlinxDatetimeZoneinfo())
        }
        commonTest.dependencies {
            implementation(project(":fuzzy"))
        }

        // The JVM and Android both ask java.util.TimeZone.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        // Linux and Apple read TZ and the C library's clock; Windows has its own calls.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("appleMain") { dependsOn(posixMain) }
    }
}
