plugins {
    id("kern-module")
}

description = "A path kept as the bytes the system gave, under one set of rules on every target: Path, OsString " +
    "and their components."

kotlin {
    applyDefaultHierarchyTemplate()

    kernAllTargets()

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    sourceSets {
        // The JVM and Android both reach java.nio.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        commonMain.dependencies {
            // The flavour is the host's OS.
            implementation(project(":host"))
            api(project(":text"))
            // api: the bridges take kotlinx-io's Path.
            api(libs.kotlinx.io.core)
        }

        jvmTest.dependencies {
            implementation(project(":test-support"))
        }
    }
}
