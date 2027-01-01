package com.fromwau.kern.crash.screen

import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Names the process a restarted app replaces. */
internal const val REPLACES_VARIABLE = "KERN_CRASH_SCREEN_REPLACES"

/**
 * Set by a packaged app's launcher on Linux, which reads its command line as the JVM's where it finds a number here. It
 * is empty in a process the JVM started again with such a command line, as it does for some `LD_LIBRARY_PATH`.
 */
private const val LAUNCHER_VARIABLE = "_JPACKAGE_LAUNCHER"
private const val COMMAND_LINE_OF_JVM = "0"

private val REPLACED_LIMIT = 5.seconds
private const val REPLACED_POLL_MILLIS = 20L

/** Linux computes a start time from a boot time that moves with the clock. */
private const val SAME_START_MILLIS = 10_000L

/**
 * The command that started the process [info] is of, with its arguments; null where either is not known.
 *
 * @param commandLine the whole command line from the system, null where it gives none. It goes before the arguments
 *   Java has, which end at the first empty one on Linux.
 */
internal fun relaunchCommand(
    info: ProcessHandle.Info,
    commandLine: () -> List<String>?,
): List<String>? {
    val command = info.command().orElse(null) ?: return null
    val arguments = commandLine()?.drop(1) ?: info.arguments().orElse(null)?.toList() ?: return null
    return listOf(command) + arguments
}

/**
 * The command of this process, null where it is not known or could not start the app again. Linux has the arguments in
 * `/proc`, and Java knows them on macOS unless one is empty. It knows none on Windows, so there only a packaged app
 * that had none has a command.
 */
internal fun ownCommand(): List<String>? = try {
    relaunchCommand(ProcessHandle.current().info()) {
        procCommandLine() ?: packagedCommandLine(
            appPath = System.getProperty("jpackage.app-path"),
            javaCommand = System.getProperty("sun.java.command"),
        )
    }?.takeIf { canStart(it) }
} catch (_: RuntimeException) {
    // The JDK throws a plain one where a system call for the process fails.
    null
}

private fun procCommandLine(): List<String>? = try {
    val charset = System.getProperty("sun.jnu.encoding")?.let(Charset::forName) ?: Charsets.UTF_8
    splitCommandLine(File("/proc/self/cmdline").readText(charset))
} catch (_: IOException) {
    null
}

/** The arguments in [text], each of which a NUL ends. */
internal fun splitCommandLine(text: String): List<String>? =
    text.removeSuffix("\u0000").takeIf { it.isNotEmpty() }?.split('\u0000')

/**
 * The command line of a packaged app that had no arguments, null where it may have had some. [javaCommand] is the main
 * class with every argument after a space, so without a space there were none.
 */
internal fun packagedCommandLine(
    appPath: String?,
    javaCommand: String?,
): List<String>? = if (appPath == null || javaCommand == null || ' ' in javaCommand) null else listOf(appPath)

/**
 * Whether the files [command] starts from are there, and still will be once this process is gone. An update may have
 * replaced the program, an argument file of `java` is often a temporary one, and an AppImage, which names its mounted
 * folder in [appDir], takes that away with its process.
 */
internal fun canStart(
    command: List<String>,
    appDir: String? = System.getenv("APPDIR"),
): Boolean {
    val program = File(command.first())
    if (!program.isFile || !program.canExecute()) return false
    if (!appDir.isNullOrEmpty() && program.startsWith(appDir)) return false
    if (program.nameWithoutExtension !in JAVA_LAUNCHERS) return true
    // Any @ argument, as where the app's own begin is not known; two stand for one in the text.
    return command.drop(1)
        .filter { it.startsWith('@') && !it.startsWith("@@") }
        .all { File(it.drop(1)).isFile }
}

private val JAVA_LAUNCHERS = setOf("java", "javaw")

/** Starts [command] as a process that waits for this one in its [CrashScreens.install]; false where it cannot start. */
internal fun startAgain(command: List<String>): Boolean = try {
    // Looked at again, as the user may have read for a while.
    val isStarting = canStart(command)
    if (isStarting) {
        val builder = ProcessBuilder(command).inheritIO()
        builder.environment().prepareForRelaunch(ReplacedProcess.of(ProcessHandle.current()))
        val _ = builder.start()
    }
    isStarting
} catch (e: IOException) {
    e.printStackTrace()
    false
}

internal fun MutableMap<String, String>.prepareForRelaunch(replaced: ReplacedProcess) {
    if (this[LAUNCHER_VARIABLE] == "") {
        this[LAUNCHER_VARIABLE] = COMMAND_LINE_OF_JVM
    } else {
        val _ = remove(LAUNCHER_VARIABLE)
    }
    this[REPLACES_VARIABLE] = replaced.toText()
}

/**
 * A process by its [pid] and the time it started, in milliseconds since 1970, null where the system does not say. The
 * time keeps a later process with the same number from being taken for it. Java cannot take a variable out of its own
 * environment, so the app's children inherit this too, and for them it names a process long gone.
 */
internal data class ReplacedProcess(val pid: Long, val startedAt: Long?) {
    fun toText(): String = if (startedAt == null) "$pid" else "$pid:$startedAt"

    fun isRunning(): Boolean {
        val found = ProcessHandle.of(pid).orElse(null)?.takeIf { it.isAlive } ?: return false
        val foundStart = of(found).startedAt
        return startedAt == null || foundStart == null || abs(foundStart - startedAt) < SAME_START_MILLIS
    }

    companion object {
        fun of(process: ProcessHandle): ReplacedProcess = ReplacedProcess(
            pid = process.pid(),
            startedAt = process.info().startInstant().orElse(null)?.toEpochMilli(),
        )

        fun fromTextOrNull(text: String): ReplacedProcess? {
            val parts = text.split(':')
            val pid = parts[0].toLongOrNull() ?: return null
            return when (parts.size) {
                1 -> ReplacedProcess(pid, startedAt = null)
                2 -> parts[1].toLongOrNull()?.let { ReplacedProcess(pid, it) }
                else -> null
            }
        }
    }
}

/** Waits for the process [text] names to end, so that the app does not meet a lock it still holds. */
internal fun awaitReplacedProcess(
    text: String?,
    limit: Duration = REPLACED_LIMIT,
) {
    val replaced = text?.let(ReplacedProcess::fromTextOrNull) ?: return
    val deadline = TimeSource.Monotonic.markNow() + limit
    try {
        while (replaced.isRunning() && deadline.hasNotPassedNow()) Thread.sleep(REPLACED_POLL_MILLIS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    } catch (_: RuntimeException) {
        // The JDK throws a plain one where a system call for the process fails, and the app starts all the same.
    }
}
