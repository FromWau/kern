plugins {
    id("kern-module")
}

description = "Facts about the process kern runs in, read once for every kern module: not for direct use."

kotlin {
    // Every target of the modules that use it: env, the widest, builds for all of them.
    kernAllTargets()

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    sourceSets {
        // The JVM and Android both read the JDK's system properties.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        commonMain.dependencies {
            // api: everything here is marked with text's InternalKernApi.
            api(project(":text"))
        }
    }
}
