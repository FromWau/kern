import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import java.util.Properties

plugins {
    id("kern-module")
}

description = "Child processes for Kotlin Multiplatform on the JVM and Linux: start a program with an argument list, " +
    "read its output as it arrives, and stop it when you decide to."

kotlin {
    compilerOptions {
        // SystemStarter is an expect object, which Kotlin still marks as Beta.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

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
            api(libs.kotlinx.io.core)
            // The child's output decoded as every kern module decodes text.
            implementation(project(":text"))
            // api: InvalidCommand names env's NameProblem, kern's one rule for a variable's name.
            api(project(":env"))
            // api: Unsupported names the DirsError of the cache folder kern's spawn helper falls back to on the JVM.
            api(project(":dirs"))
        }

        jvmMain.dependencies {
            // The open, descriptor and message flags, the msghdr and pollfd layouts and C strings the FFM child hands
            // libc.
            implementation(project(":ffm"))
            // The spawn helper's cache folder, refused and written as a private Writer refuses and writes one.
            implementation(project(":fs"))
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":result-test"))
        }
    }
}

// The JVM starts every child through this helper, which opens the child's pidfd from inside it: C over the child code
// spawn.def shares, built with Kotlin/Native's own clang against the linuxX64 sysroot, so its glibc floor is the same.
val buildSpawnHelper by tasks.registering(Exec::class) {
    val sources = layout.projectDirectory.dir("src/nativeInterop")
    val output = layout.buildDirectory.file("spawnHelper/spawn-helper")
    inputs.dir(sources)
    outputs.file(output)
    dependsOn("cinteropSpawnLinuxX64")
    val konanData = providers.environmentVariable("KONAN_DATA_DIR")
        .orElse(providers.systemProperty("user.home").map { "$it/.konan" })
    val kotlinVersion = getKotlinPluginVersion()
    doFirst {
        // The toolchain this Kotlin/Native builds linuxX64 with, as older ones stay beside it after an upgrade.
        val konan = File(konanData.get(), "kotlin-native-prebuilt-linux-x86_64-$kotlinVersion/konan/konan.properties")
        val names = Properties().apply { konan.reader().use { load(it) } }
        val dependencies = File(konanData.get(), "dependencies")
        val llvm = dependencies.resolve(names.getProperty("llvm.linux_x64.user"))
        val gcc = dependencies.resolve(names.getProperty("toolchainDependency.linux_x64"))
        output.get().asFile.parentFile.mkdirs()
        commandLine(
            llvm.resolve("bin/clang").path,
            "-target", "x86_64-unknown-linux-gnu",
            "--sysroot=${gcc.resolve("x86_64-unknown-linux-gnu/sysroot").path}",
            "--gcc-toolchain=${gcc.path}",
            "-fuse-ld=lld",
            "-O2",
            "-Wall",
            "-Wno-unused-function",
            "-I", sources.dir("cinterop").asFile.path,
            sources.file("helper/spawn_helper.c").asFile.path,
            "-o", output.get().asFile.path,
        )
    }
}

val packSpawnHelper by tasks.registering(Sync::class) {
    from(buildSpawnHelper) {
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
