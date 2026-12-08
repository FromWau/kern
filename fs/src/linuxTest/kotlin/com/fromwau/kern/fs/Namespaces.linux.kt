@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.io.files.Path
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.PATH_MAX
import platform.posix.SIGKILL
import platform.posix.STDERR_FILENO
import platform.posix.STDOUT_FILENO
import platform.posix.WNOHANG
import platform.posix._exit
import platform.posix.close
import platform.posix.dup2
import platform.posix.execvp
import platform.posix.fork
import platform.posix.getenv
import platform.posix.kill
import platform.posix.open
import platform.posix.readlink
import platform.posix.usleep
import platform.posix.waitpid

/** Set in a test binary [runTestAsNamespaceRoot] started, so a test can tell it runs as root of its own namespace. */
private const val IN_NAMESPACE = "KERN_FS_TEST_IN_NAMESPACE"

/** Whether this process is a test binary [runTestAsNamespaceRoot] started. */
internal val inTestNamespace: Boolean get() = getenv(IN_NAMESPACE)?.toKString() == "1"

/** Whether `unshare -rm` can make a user and mount namespace here, which needs the tool and the namespaces. */
internal fun canUnshare(log: Path): Boolean = runWithLog(listOf("unshare", "-rm", "true"), log) == 0

/**
 * Runs the tests [filter] names, as `--ktest_filter` takes it, in a child of this test binary that is root of a user
 * namespace of its own with its own mounts, `unshare -rm`, after running [setup] there with `sh`, which gets [args] as
 * `$1` on. Its output goes to [log]. Answers the wait status, 0 once the tests passed, or null when it ran too long.
 */
internal fun runTestAsNamespaceRoot(
    filter: String,
    log: Path,
    setup: String = ":",
    vararg args: String,
): Int? {
    val self = memScoped {
        val buffer = allocArray<ByteVar>(PATH_MAX)
        val length = readlink("/proc/self/exe", buffer, (PATH_MAX - 1).convert())
        check(length > 0) { "no path to this test binary" }
        buffer[length] = 0
        buffer.toKString()
    }
    val script = "$setup && $IN_NAMESPACE=1 exec \"\$0\" \"--ktest_filter=$filter\""
    return runWithLog(listOf("unshare", "-rm", "sh", "-c", script, self) + args, log)
}

/**
 * Runs [command], found on PATH, with its output in [log]: its wait status, or null when it ran too long. The child
 * makes system calls only before it execs, since a forked process keeps just the thread that forked it.
 */
private fun runWithLog(
    command: List<String>,
    log: Path,
): Int? = memScoped {
    val arguments = allocArrayOf(command.map { it.cstr.ptr } + listOf(null))
    val output = open(log.toString(), O_WRONLY or O_CREAT or O_TRUNC or O_CLOEXEC, 0b110_000_000)
    check(output >= 0) { "cannot open $log" }
    val pid = fork()
    check(pid >= 0) { "fork failed" }
    if (pid == 0) {
        dup2(output, STDOUT_FILENO)
        dup2(output, STDERR_FILENO)
        execvp(command.first(), arguments)
        _exit(127)
    }
    close(output)
    val status = alloc<IntVar>()
    repeat(CHILD_POLLS) {
        if (waitpid(pid, status.ptr, WNOHANG) == pid) return status.value
        usleep(CHILD_POLL_MICROS.convert())
    }
    kill(pid, SIGKILL)
    waitpid(pid, null, 0)
    null
}

private const val CHILD_POLLS = 3000

private const val CHILD_POLL_MICROS = 20_000
