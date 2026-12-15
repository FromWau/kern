@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.spawn.KERN_EXEC_WRITE_TOOK_NONE
import com.fromwau.kern.exec.spawn.kern_exec_eventfd
import com.fromwau.kern.exec.spawn.kern_exec_pipe
import com.fromwau.kern.exec.spawn.kern_exec_spawn
import com.fromwau.kern.exec.spawn.kern_exec_start_thread
import com.fromwau.kern.exec.spawn.kern_exec_write_all
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.encodeUtf8
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.F_DUPFD_CLOEXEC
import platform.posix.O_APPEND
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_NOCTTY
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.open

/** [ChildStarter] through Kotlin/Native's libc bindings and spawn.def. */
internal object LinuxStarter : ChildStarter {
    override fun startCalls(): ChildCalls = LinuxCalls

    override fun <T> streamCalls(body: (StreamCalls) -> T): T = body(LinuxStreamCalls)

    override fun startThread(
        command: Command,
        role: String,
        events: ChildEvents,
        body: () -> Unit,
    ): ExecError.StartError? {
        events.reached(ChildStep.ThreadStart)
        val reference = StableRef.create(body)
        val failure = kern_exec_start_thread(staticCFunction(::runThread), reference.asCPointer())
        if (failure == 0) return null
        reference.dispose()
        return command.startFailed(failure)
    }

    override fun <T> readerCalls(body: (ChildCalls) -> T): T = body(LinuxCalls)

    override fun writeAll(
        fd: Int,
        bytes: ByteArray,
    ): ExecError.StdinFailed? {
        val failure = if (bytes.isEmpty()) {
            kern_exec_write_all(fd, null, 0u)
        } else {
            bytes.usePinned { kern_exec_write_all(fd, it.addressOf(0), bytes.size.convert()) }
        }
        return when (failure) {
            0 -> null
            KERN_EXEC_WRITE_TOOK_NONE -> WROTE_NONE
            else -> ExecError.StdinFailed(SystemCause.ofErrno(failure), failure)
        }
    }

    override fun spawn(
        command: Command,
        name: String,
        program: String,
        environment: List<ByteArray>,
        fds: StartFds,
    ): Result<Spawned, ExecError.StartError> = memScoped {
        val error = alloc<IntVar>()
        val pidfd = alloc<IntVar>()
        val result = kern_exec_spawn(
            cPath(Path(program)),
            cStrings(command.argv.map { it.encodeUtf8() }),
            cStrings(environment),
            command.workingDirectory?.let { cPath(it) },
            fds.stdinChild,
            fds.stdoutChild,
            fds.stderrChild,
            if (command.newSession) 1 else 0,
            error.ptr,
            pidfd.ptr,
        )
        if (result > 0) return Ok(Spawned(result, pidfd.value))
        val step = StartStep.fromOrNull(-result)
        Err(command.startFailure(step, error.value, name, program))
    }
}

/** [StreamCalls] through Kotlin/Native's libc bindings and spawn.def. */
private object LinuxStreamCalls : StreamCalls {
    override fun pipe(
        nonblockingRead: Boolean,
        ends: IntArray,
    ): Int = ends.usePinned { kern_exec_pipe(it.addressOf(0), if (nonblockingRead) 1 else 0) }

    override fun openDevNull(write: Boolean): CallAnswer =
        opened(open("/dev/null", (if (write) O_WRONLY else O_RDONLY) or O_CLOEXEC))

    override fun duplicate(fd: Int): CallAnswer = opened(fcntl(fd, F_DUPFD_CLOEXEC, 3))

    override fun openOutputFile(
        path: Path,
        append: Boolean,
    ): CallAnswer {
        val flags = O_WRONLY or O_CREAT or O_NOCTTY or O_CLOEXEC or if (append) O_APPEND else O_TRUNC
        return opened(memScoped { open(cPath(path), flags, NEW_FILE_MODE) })
    }

    override fun eventfd(): CallAnswer = opened(kern_exec_eventfd())

    private fun opened(fd: Int): CallAnswer = if (fd >= 0) CallAnswer.of(fd) else CallAnswer.failed(errno)
}

/** A null-terminated C array of [strings], each NUL-terminated, freed with this scope. */
internal fun MemScope.cStrings(strings: List<ByteArray>): CPointer<CPointerVar<ByteVar>> {
    val array = allocArray<CPointerVar<ByteVar>>(strings.size + 1)
    strings.forEachIndexed { index, bytes ->
        val string = allocArray<ByteVar>(bytes.size + 1)
        bytes.forEachIndexed { at, byte -> string[at] = byte }
        string[bytes.size] = 0
        array[index] = string
    }
    array[strings.size] = null
    return array
}

private fun runThread(argument: COpaquePointer?): COpaquePointer? {
    val reference = argument?.asStableRef<() -> Unit>() ?: return null
    val body = reference.get()
    reference.dispose()
    body()
    return null
}
