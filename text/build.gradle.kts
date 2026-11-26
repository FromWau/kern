plugins {
    id("kern-module")
}

description = "kern's own text rules, shared by its modules so they cannot drift apart: not for direct use."

kotlin {
    // Every target of the modules that use it: env, the widest, builds for all of them.
    kernAllTargets()

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }
}
