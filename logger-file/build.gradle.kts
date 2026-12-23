plugins {
    id("kern-module")
}

description = "A log file sink for kern:logger: FileSink appends each entry to a file in one write, starts a new " +
    "file when the old one is rotated, deleted or full, and reports every failure as kern:fs's typed FileError."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom sets below keeps both.
    applyDefaultHierarchyTemplate()

    sourceSets {
        // JVM and Android load a class at its first use, which a full heap can break for good.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        commonMain.dependencies {
            // Lines written as UTF-8 as every kern module writes text.
            implementation(project(":text"))
            // api: FileSink is a LogSink and takes a Path, and its failures carry kern:fs's FileError.
            api(project(":logger"))
            api(project(":fs"))
            api(project(":path"))

            implementation(libs.kotlinx.atomicfu)
        }

        commonTest.dependencies {
            implementation(project(":fs-test"))
            implementation(project(":logger-test"))
            implementation(project(":test-support"))
            implementation(project(":result-test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}
