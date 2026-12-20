// Adds libcMatrixJvmTest to every module with JVM tests: it builds them and writes how to run them without Gradle,
// so a container holding only a JDK runs them as the module's own jvmTest task would.

abstract class WriteJvmTestLaunch : DefaultTask() {
    @get:Classpath
    abstract val classpath: ConfigurableFileCollection

    @get:Classpath
    abstract val testClassesDirs: ConfigurableFileCollection

    @get:Input
    abstract val jvmArgs: ListProperty<String>

    @get:Input
    abstract val systemProperties: MapProperty<String, String>

    @get:Input
    abstract val environment: MapProperty<String, String>

    @get:Input
    abstract val workingDir: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun write() {
        val out = outputDir.get().asFile
        val path = classpath.files.joinToString(File.pathSeparator) { it.absolutePath }
        val args = jvmArgs.get() +
            systemProperties.get().map { (key, value) -> "-D$key=$value" } +
            listOf("-cp", path, "org.junit.platform.console.ConsoleLauncher")
        out.resolve("args").writeText(args.joinToString("\n") { quoted(it) } + "\n")
        out.resolve("classpath").writeText(classpath.files.joinToString("") { it.absolutePath + "\n" })
        out.resolve("test-classes").writeText(testClassesDirs.files.joinToString(File.pathSeparator) + "\n")
        out.resolve("dir").writeText(workingDir.get() + "\n")
        // Only what the task sets itself: the rest is the host's own environment, which the container has its own of.
        val own = environment.get().filter { (key, value) -> System.getenv(key) != value }
        own.forEach { (key, value) ->
            require('\n' !in value) { "$key holds a line break, which docker's --env-file cannot carry" }
        }
        out.resolve("env").writeText(own.entries.joinToString("") { (key, value) -> "$key=$value\n" })
    }

    // The quoting of a java @argfile.
    private fun quoted(arg: String): String = "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

// Only kern's library modules, whose tests run on JUnit through kotlin-test: elsewhere the launcher has no JUnit version
// to align with. After evaluation, so the configuration exists before any task does: CI's warm-up applies this script
// too, so its resolution downloads the launcher for the libc matrix job.
gradle.lifecycle.afterProject {
    if (!plugins.hasPlugin("kern-module")) return@afterProject
    val testRuntime = configurations.findByName("jvmTestRuntimeClasspath") ?: return@afterProject
    // Resolved with the tests' own classpath, so the launcher gets the JUnit Platform version the tests run on.
    val launcher = configurations.create("libcMatrixLauncher") {
        isCanBeConsumed = false
        extendsFrom(testRuntime)
    }
    dependencies.add(launcher.name, "org.junit.platform:junit-platform-console")
    tasks.register<WriteJvmTestLaunch>("libcMatrixJvmTest") {
        description = "Builds the JVM tests and writes the java command that runs them in the libc matrix."
        val jvmTest = tasks.named<Test>("jvmTest")
        classpath.from(jvmTest.map { it.classpath }, launcher)
        testClassesDirs.from(jvmTest.map { it.testClassesDirs })
        jvmArgs.set(jvmTest.map { it.jvmArgs.orEmpty() })
        systemProperties.set(jvmTest.map { test -> test.systemProperties.mapValues { it.value.toString() } })
        environment.set(jvmTest.map { test -> test.environment.mapValues { it.value.toString() } })
        workingDir.set(jvmTest.map { it.workingDir.absolutePath })
        outputDir.set(layout.buildDirectory.dir("libc-matrix/jvmTest"))
    }
}
