plugins {
    id("kern-module")
}

description = "kern's own text rules, shared by its modules so they cannot drift apart: not for direct use."

kotlin {
    // It has no platform code, so it builds every target, which also covers every module that uses it.
    kernEveryTarget()

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    sourceSets {
        commonMain.dependencies {
            // api: ChunkedLines answers a Result.
            api(project(":result"))
        }
    }
}
