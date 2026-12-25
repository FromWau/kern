plugins {
    id("kern-module")
}

description = "The Linux and macOS constants, struct layouts and C strings kern's modules hand to libc on the JVM and Android: " +
    "not for direct use."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    sourceSets {
        // Android opens files with the JVM's flags, through Os.open where the JVM goes through FFM.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        commonMain.dependencies {
            // api: everything here is marked with text's InternalKernApi.
            api(project(":text"))
            // Whether this is Linux or macOS, whose numbers differ.
            implementation(project(":host"))
        }
    }
}
