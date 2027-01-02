import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.HostManager

plugins {
    id("kern-module")
    alias(libs.plugins.kotlinSerialization)
}

description = "A Kotlin Multiplatform logger that throws nothing unless the stack or the memory is full: every " +
    "destination is a sink with its own queue and worker, so a log call waits for the disk only where you ask for " +
    "that, and every failure is a typed error."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
        // QueueLock is an expect class, which Kotlin still marks as Beta.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    // Declaring a source set by hand switches the default hierarchy off, which strands nativeMain and every leaf
    // under it. Re-applying it before the custom sets below keeps both.
    applyDefaultHierarchyTemplate()

    jvm {
        compilerOptions {
            // An invokedynamic call that first runs on a full heap or stack fails ever after, and with it the log call,
            // flush or worker it stands in. Classes made ahead do not.
            freeCompilerArgs.addAll("-Xstring-concat=inline", "-Xlambdas=class", "-Xsam-conversions=class")
        }
    }

    kernLoggerTargets()
    kernThreadedTest()

    // The unified log wants its format as a constant in the program's file, which takes C, from
    // src/nativeInterop/cinterop/oslog.def. Only a Mac can build that C, and elsewhere Kotlin would leave out this
    // module for Apple, with every module that uses it. So another host compiles a stand-in; releases come from a Mac.
    val isMac = HostManager.hostIsMac
    if (isMac) {
        targets.withType<KotlinNativeTarget>()
            .matching { it.konanTarget.family.isAppleFamily }
            .configureEach { compilations.getByName("main").cinterops.create("oslog") }
    }

    // The tests that start Node.js processes of their own, which take over Mocha's 2 seconds on a busy machine, get a
    // run with a limit above the 20 seconds of such a process. Every other test keeps the 2 seconds.
    js {
        nodejs {
            val startingNode = listOf("Child", "Pipe", "ProgramEnd").map { "*.${it}NodeTest.*" }
            testRuns.getByName("test").filter { startingNode.forEach(::excludeTestsMatching) }
            testRuns.create("childProcess") {
                filter { startingNode.forEach(::includeTestsMatching) }
                executionTask.configure { useMocha { timeout = "30s" } }
            }
        }
    }

    sourceSets {
        // Every target with standard streams, a file system and a thread that may block: all but the
        // browser-hosted JS and Wasm.
        val stdioMain = create("stdioMain") {
            dependsOn(commonMain.get())
        }
        nativeMain.get().dependsOn(stdioMain)

        // JVM and Android block a thread and track the writing sink the same way.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(stdioMain)
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        // Linux and Apple read the local zone through POSIX localtime_r, which Windows does not have.
        val posixMain = create("posixMain") {
            dependsOn(nativeMain.get())
        }
        linuxMain.get().dependsOn(posixMain)
        whenPresent("appleMain") {
            dependsOn(posixMain)
            kotlin.srcDir(if (isMac) "src/appleOnMac/kotlin" else "src/appleElsewhere/kotlin")
        }

        // Where a program owns a terminal: StdoutSink and StderrSink. Android and iOS route both streams nowhere a
        // user reads, so they are left out.
        val desktopMain = create("desktopMain") {
            dependsOn(stdioMain)
        }
        listOf(jvmMain, linuxMain).forEach { it.get().dependsOn(desktopMain) }
        listOf("mingwMain", "macosMain").forEach { whenPresent(it) { dependsOn(desktopMain) } }

        commonMain.dependencies {
            // Unpaired surrogates replaced as every kern module replaces them.
            implementation(project(":text"))
            // api: Result, EmptyResult and ResultError appear in every public signature; StateFlow in sinks and
            // health.
            api(project(":result"))
            api(libs.kotlinx.coroutines.core)
            // api: a LogFormat may return Styled text, and LogLevel.style is a Style.
            api(project(":terminal"))

            implementation(libs.kotlinx.atomicfu)
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.serialization.json)
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":logger-test"))
            implementation(project(":result-test"))
            implementation(project(":terminal-test"))
            implementation(libs.kotlinx.coroutines.test)
            // Named zones with the same rules on every target and host, whatever database the system holds.
            implementation(kotlinxDatetimeZoneinfo())
        }
    }
}

// A run added by hand is part of no other task, so CI would leave it out.
tasks.named("jsTest") { dependsOn("jsNodeChildProcessTest") }

// Nothing in a build against a publish with the stand-in for oslog.def shows it, only the saved log on a device.
if (!HostManager.hostIsMac) {
    val applePublications = kotlin.targets.withType<KotlinNativeTarget>()
        .matching { it.konanTarget.family.isAppleFamily }
        .names
    val localPublishes = applePublications.map { name ->
        "publish${name.replaceFirstChar(Char::uppercase)}PublicationToMavenLocal"
    }
    tasks.withType<PublishToMavenLocal>()
        .matching { it.name in localPublishes }
        .configureEach {
            doFirst {
                logger.warn("$path was not built on a Mac: `log show` prints <compose failure> for its log lines.")
            }
        }
    // Before the first upload, as a version that is half there cannot be published again.
    gradle.taskGraph.whenReady {
        val refused = allTasks.filterIsInstance<PublishToMavenRepository>()
            .filter { it.project == project && it.publication.name in applePublications }
        require(refused.isEmpty()) {
            "The logger's Apple files must be published from a Mac: elsewhere `log show` prints <compose failure> " +
                "for its log lines. Refused: ${refused.joinToString { it.path }}"
        }
    }
}
