import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    id("kern-module")
}

description = "Child processes for Kotlin Multiplatform on the JVM and Linux: start a program with an argument list, " +
    "read its output as it arrives, and stop it when you decide to."

kotlin {
    kernLinuxArm64()

    // Starting a child is C, from src/nativeInterop/cinterop/spawn.def: only async-signal-safe calls may run between
    // fork and exec, and Kotlin is not one.
    targets.withType<KotlinNativeTarget>().configureEach {
        compilations.getByName("main").cinterops.create("spawn") { includeDirs("src/nativeInterop/cinterop") }
        // ForkSignalTest's signal handler, which has to be C as well.
        compilations.getByName("test").cinterops.create("forkProbe")
    }

    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    sourceSets {
        commonMain.dependencies {
            // api: an error names host's SystemCause and NativeUnavailable, which every kern module shares.
            api(project(":host"))
            // api: start returns a Result.
            api(project(":result"))
            // api: a Command's working directory is a Path.
            api(project(":path"))
            // The child's output decoded as every kern module decodes text.
            implementation(project(":text"))
            // api: InvalidCommand names env's NameProblem, kern's one rule for a variable's name.
            api(project(":env"))
            // api: Unsupported names the DirsError of the cache folder kern's spawn helper falls back to on the JVM.
            api(project(":dirs"))
        }

        jvmMain.dependencies {
            // The libc handles, errno capture, flags, struct layouts and C strings the FFM child hands libc.
            implementation(project(":ffm"))
            // privateWriter, which checks and writes the spawn helper's cache folder.
            implementation(project(":fs"))
            // The messages to the spawn helper, framed in a Buffer.
            implementation(libs.kotlinx.io.core)
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":result-test"))
        }
    }
}

// The JVM starts every child through this helper, which opens the child's pidfd from inside it: C over the child code
// spawn.def shares, built as one static musl executable, so it runs alike on glibc, musl and distroless systems.
val buildSpawnHelper = tasks.register<Exec>("buildSpawnHelper") {
    val sources = layout.projectDirectory.dir("src/nativeInterop")
    val output = layout.buildDirectory.file("spawnHelper/spawn-helper")
    inputs.dir(sources)
    outputs.file(output)
    val searchPath = providers.environmentVariable("PATH").orElse("")
    doFirst {
        val compiler = searchPath.get().split(File.pathSeparator).filter { it.isNotEmpty() }
            .map { File(it, "musl-gcc") }.firstOrNull { it.canExecute() }
            ?: throw GradleException(
                "kern:exec builds its spawn helper with musl-gcc, which is not on PATH. Install musl: " +
                    "`pacman -S musl` on Arch, `apt install musl-tools` on Debian and Ubuntu.",
            )
        // The jar holds the helper as linux-x86_64 code, and musl-gcc builds for the CPU of the gcc it wraps.
        val machine = ProcessBuilder(compiler.path, "-dumpmachine").start().inputStream.reader().readText().trim()
        if (!machine.startsWith("x86_64-")) {
            throw GradleException("kern:exec's spawn helper is x86_64 code, but ${compiler.path} builds for $machine.")
        }
        output.get().asFile.parentFile.mkdirs()
        commandLine(
            compiler.path,
            "-static",
            "-O2",
            "-Wall",
            "-Wno-unused-function",
            "-I", sources.dir("cinterop").asFile.path,
            sources.file("helper/spawn_helper.c").asFile.path,
            "-o", output.get().asFile.path,
        )
    }
}

// A host without musl-gcc, such as the release job on macOS, takes the helper a Linux job built: -Pkern.spawnHelper=<file>.
val prebuiltSpawnHelper = providers.gradleProperty("kern.spawnHelper").map { file(it) }

val packSpawnHelper = tasks.register<Sync>("packSpawnHelper") {
    from(if (prebuiltSpawnHelper.isPresent) prebuiltSpawnHelper else buildSpawnHelper) {
        into("kern/exec/linux-x86_64")
        rename { "spawn-helper" }
    }
    into(layout.buildDirectory.dir("generated/spawnHelper"))
}

kotlin.sourceSets.named("jvmMain") { resources.srcDir(packSpawnHelper) }

// The protocol test checks the JVM's values against the C sources the helper is built from.
tasks.withType<Test>().configureEach {
    systemProperty("kern.exec.nativeSources", layout.projectDirectory.dir("src/nativeInterop").asFile.path)
}
