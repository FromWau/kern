plugins {
    id("kern-module")
}

description = "kern's own text rules, shared by its modules so they cannot drift apart: not for direct use."

kotlin {
    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    // Every target, which also covers every module that uses it.
    kernEveryTarget()

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    sourceSets {
        // Only Windows separates names with `\` too, so mingw always does and the JVM asks where it runs; elsewhere it
        // is a character in a name, as POSIX has it.
        val slashOnlyMain = create("slashOnlyMain") {
            dependsOn(commonMain.get())
        }
        listOf("androidMain", "linuxMain", "appleMain", "androidNativeMain", "webMain", "wasmWasiMain")
            .forEach { whenPresent(it) { dependsOn(slashOnlyMain) } }

        commonMain.dependencies {
            // api: ChunkedLines answers a Result.
            api(project(":result"))
        }
    }
}
