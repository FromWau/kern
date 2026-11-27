plugins {
    id("kern-module")
    alias(libs.plugins.kotlinSerialization)
}

description = "A typed-error Result for Kotlin Multiplatform: an expected failure is a value carrying " +
    "your own error type, not a thrown exception."

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom set below keeps both.
    applyDefaultHierarchyTemplate()

    kernEveryTarget()
    // A race test spins on one thread until another moves, which never happens on the single JS or Wasm thread.
    kernThreadedTest()

    sourceSets {
        // Only the JVM and Android need a ThreadLocal for a per-thread value, and can make a throwable keep no stack
        // trace or suppressed exceptions.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        val nonJvmMain = create("nonJvmMain") {
            dependsOn(commonMain.get())
        }
        nativeMain.get().dependsOn(nonJvmMain)
        listOf("webMain", "wasmWasiMain").forEach { whenPresent(it) { dependsOn(nonJvmMain) } }

        commonMain.dependencies {
            // compileOnly, never implementation: on JVM and Android a consumer that does not serialize a
            // Result resolves only the standard library, because nothing loads the serializer.
            compileOnly(libs.kotlinx.serialization.core)
        }

        // NOTE: compileOnly is not yet supported on native, JS or Wasm, so it has to be exposed as api there and
        // a consumer on those targets resolves it whether or not they serialize:
        // https://youtrack.jetbrains.com/issue/KT-78948
        // Same split kotlinx-datetime publishes. Drop this once the issue closes.
        nativeMain.dependencies { api(libs.kotlinx.serialization.core) }
        listOf("webMain", "wasmWasiMain").forEach { name ->
            whenPresent(name) { dependencies { api(libs.kotlinx.serialization.core) } }
        }

        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}
