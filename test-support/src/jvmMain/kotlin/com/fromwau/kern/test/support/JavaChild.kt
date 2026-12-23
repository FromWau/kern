package com.fromwau.kern.test.support

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The `java` of the runtime running these tests, so a child runs on the same JDK as its parent's test task. */
public val javaExecutable: String = File(File(System.getProperty("java.home"), "bin"), "java").absolutePath

/** The class path of these tests, on which a child finds their `main` objects. */
public val testClassPath: String = System.getProperty("java.class.path")

/** A command line that runs [mainClass]'s `main` with [args] in a JVM of its own, [jvmArgs] before its class path. */
public fun javaCommand(
    mainClass: KClass<*>,
    vararg args: String,
    jvmArgs: List<String> = emptyList(),
): List<String> = javaCommand(mainClass.java.name, *args, jvmArgs = jvmArgs)

/** [javaCommand] for a class named [mainClass], such as the `FileNameKt` class of a top-level `main`. */
public fun javaCommand(
    mainClass: String,
    vararg args: String,
    jvmArgs: List<String> = emptyList(),
): List<String> = listOf(javaExecutable) + jvmArgs + listOf("-cp", testClassPath, mainClass) + args

/** How a [runToEnd] child ended: its exit code, null when it was killed at the timeout, and all it printed. */
public data class Ended(
    val code: Int?,
    val output: String,
)

/**
 * Runs [command] to its end, with standard error merged into standard output, and kills it once [timeout] has passed.
 * [environment] sets a variable to a value, or removes it for null, after [inherit] kept this process's variables or
 * started from none. It runs in [directory], or in this process's working directory for null. The output goes to a
 * file, not a pipe, so the timeout bounds a child that never ends rather than a read that never returns.
 */
public fun runToEnd(
    command: List<String>,
    timeout: Duration = 60.seconds,
    environment: Map<String, String?> = emptyMap(),
    inherit: Boolean = true,
    directory: File? = null,
): Ended {
    val output = File.createTempFile("kern-test-child", ".txt")
    try {
        val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output).directory(directory)
        if (!inherit) builder.environment().clear()
        for ((val name = key, val value) in environment) {
            if (value == null) builder.environment().remove(name) else builder.environment()[name] = value
        }
        val process = builder.start()
        val ended = process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        if (!ended) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
        return Ended(if (ended) process.exitValue() else null, output.readText())
    } finally {
        output.delete()
    }
}
