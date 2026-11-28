plugins {
    id("kern-module")
}

description = "kern:terminal for coroutine code: writes a Flow to standard output in chunks, stopping at the first " +
    "failed write to standard output."

kotlin {
    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and
    // every leaf under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    kernTerminalTargets()

    sourceSets {
        commonMain.dependencies {
            // api: Terminal, WriteError and Flow appear in this module's signatures.
            api(project(":terminal"))
            api(libs.kotlinx.coroutines.core)
        }

        commonTest.dependencies {
            implementation(project(":terminal-test"))
            implementation(project(":test-support"))
            implementation(libs.kotlinx.coroutines.test)
        }

        // The targets with Dispatchers.IO, where a write that blocks gets a thread of its own.
        val blockingMain = create("blockingMain") {
            dependsOn(commonMain.get())
        }
        listOf(jvmMain, androidMain, nativeMain).forEach { it.get().dependsOn(blockingMain) }
    }
}
