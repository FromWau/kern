@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.process

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.cinterop.wcstr
import platform.windows.CTRL_BREAK_EVENT
import platform.windows.CTRL_CLOSE_EVENT
import platform.windows.CTRL_C_EVENT
import platform.windows.CloseHandle
import platform.windows.CreatePipe
import platform.windows.CreateProcessW
import platform.windows.DWORD
import platform.windows.DWORDVar
import platform.windows.FALSE
import platform.windows.GenerateConsoleCtrlEvent
import platform.windows.GetExitCodeProcess
import platform.windows.GetLastError
import platform.windows.GetModuleFileNameW
import platform.windows.GetStdHandle
import platform.windows.HANDLE
import platform.windows.HANDLEVar
import platform.windows.HANDLE_FLAG_INHERIT
import platform.windows.PROCESS_INFORMATION
import platform.windows.PeekNamedPipe
import platform.windows.ReadFile
import platform.windows.SECURITY_ATTRIBUTES
import platform.windows.STARTF_USESTDHANDLES
import platform.windows.STARTUPINFOW
import platform.windows.STD_ERROR_HANDLE
import platform.windows.STD_INPUT_HANDLE
import platform.windows.SetConsoleCtrlHandler
import platform.windows.SetHandleInformation
import platform.windows.Sleep
import platform.windows.TRUE
import platform.windows.TerminateProcess
import platform.windows.WAIT_OBJECT_0
import platform.windows.WCHARVar
import platform.windows.WINBOOL
import platform.windows.WaitForSingleObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

// GenerateConsoleCtrlEvent needs a console. Gradle on Windows starts the binary with one of its own (the JDK passes
// CREATE_NO_WINDOW); under wine, run it on a terminal (or `script`), not a pipe.
class ShutdownMingwTest {
    @Test
    fun `Ctrl-C runs the handler as Interrupt then exits 130`() {
        val exit = ConsoleChild.start("handle").sendThenFinish(CTRL_C_EVENT)

        assertEquals(ConsoleChild.Exit(130, listOf("handled Interrupt")), exit)
    }

    @Test
    fun `the harness gives its child Ctrl-C even when this process was started with it switched off`() {
        check(SetConsoleCtrlHandler(null, TRUE) != FALSE) { "SetConsoleCtrlHandler" }

        val exit = ConsoleChild.start("handle").sendThenFinish(CTRL_C_EVENT)

        assertEquals(ConsoleChild.Exit(130, listOf("handled Interrupt")), exit)
    }

    @Test
    fun `a stop records Ctrl-C as Interrupt then exits 130`() {
        val exit = ConsoleChild.start("stop").sendThenFinish(CTRL_C_EVENT)

        assertEquals(ConsoleChild.Exit(130, listOf("job finished after Interrupt")), exit)
    }

    // Only the mapping: wine turns Ctrl-Break into SIGQUIT, which ends a thread and runs no console handler.
    @Test
    fun `Ctrl-Break is Interrupt as Ctrl-C is`() = assertEquals(
        listOf(ShutdownRequest.Interrupt, ShutdownRequest.Interrupt, ShutdownRequest.Hangup),
        listOf(CTRL_C_EVENT, CTRL_BREAK_EVENT, CTRL_CLOSE_EVENT).map { requestFor(it.convert()) },
    )
}

private const val WAIT_MILLIS = 30_000

/** A shutdown child sharing this console, whose standard output this process reads through a pipe. */
private class ConsoleChild(
    private val process: HANDLE,
    private val output: HANDLE,
) {
    private val seen = mutableListOf<String>()
    private var pending = ""

    /** Sends [event] to every process on this console once the child is ready, then waits for the child to end. */
    fun sendThenFinish(event: Int): Exit {
        awaitLine("ready")
        if (GenerateConsoleCtrlEvent(event.convert(), 0u) == FALSE) {
            val error = GetLastError()
            TerminateProcess(process, 1u)
            fail("GenerateConsoleCtrlEvent: $error")
        }
        if (WaitForSingleObject(process, WAIT_MILLIS.convert()) != WAIT_OBJECT_0) {
            TerminateProcess(process, 1u)
            fail("the child did not exit: $seen")
        }
        readAvailable()
        val code = memScoped {
            val code = alloc<DWORDVar>()
            GetExitCodeProcess(process, code.ptr)
            code.value.toInt()
        }
        CloseHandle(process)
        CloseHandle(output)
        return Exit(code, seen.drop(1) + listOfNotNull(pending.ifEmpty { null }))
    }

    private fun awaitLine(expected: String) {
        repeat(WAIT_MILLIS / 10) {
            readAvailable()
            if (expected in seen) return
            Sleep(10u)
        }
        TerminateProcess(process, 1u)
        fail("the child did not say \"$expected\": $seen")
    }

    private fun readAvailable() = memScoped {
        val available = alloc<DWORDVar>()
        val buffer = allocArray<ByteVar>(4096)
        val read = alloc<DWORDVar>()
        while (PeekNamedPipe(output, null, 0u, null, available.ptr, null) != FALSE && available.value > 0u) {
            if (ReadFile(output, buffer, 4096u, read.ptr, null) == FALSE) break
            pending += buffer
                .readBytes(read.value.toInt())
                .decodeToString()
                .replace("\r", "")
            val lines = pending.split('\n')
            seen += lines.dropLast(1)
            pending = lines.last()
        }
    }

    data class Exit(val code: Int, val lines: List<String>)

    companion object {
        init {
            // Ctrl-C goes to every process on the console, this one too, which must outlive it.
            check(SetConsoleCtrlHandler(staticCFunction(::swallowEvent), TRUE) != FALSE) { "SetConsoleCtrlHandler" }
        }

        fun start(mode: String): ConsoleChild = memScoped {
            // A runner started in a new process group has Ctrl-C switched off, which the child would inherit.
            check(SetConsoleCtrlHandler(null, FALSE) != FALSE) { "SetConsoleCtrlHandler" }
            val inherited = alloc<SECURITY_ATTRIBUTES>()
            inherited.nLength = sizeOf<SECURITY_ATTRIBUTES>().convert()
            inherited.bInheritHandle = TRUE
            val read = alloc<HANDLEVar>()
            val write = alloc<HANDLEVar>()
            check(CreatePipe(read.ptr, write.ptr, inherited.ptr, 0u) != FALSE) { "CreatePipe: ${GetLastError()}" }
            SetHandleInformation(read.value, HANDLE_FLAG_INHERIT.convert(), 0u)

            val startup = alloc<STARTUPINFOW>()
            startup.cb = sizeOf<STARTUPINFOW>().convert()
            startup.dwFlags = STARTF_USESTDHANDLES.convert()
            startup.hStdInput = GetStdHandle(STD_INPUT_HANDLE)
            startup.hStdOutput = write.value
            startup.hStdError = GetStdHandle(STD_ERROR_HANDLE)
            val started = alloc<PROCESS_INFORMATION>()
            val commandLine = "\"${childPath()}\" \"$mode\"".wcstr.ptr
            val created = CreateProcessW(null, commandLine, null, null, TRUE, 0u, null, null, startup.ptr, started.ptr)
            CloseHandle(write.value)
            if (created == FALSE) fail("CreateProcessW: ${GetLastError()}")
            CloseHandle(started.hThread)
            ConsoleChild(checkNotNull(started.hProcess), checkNotNull(read.value))
        }

        /** The shutdown child linked next to this test binary, as `build/bin/mingwX64/<binary>/<name>.exe`. */
        private fun childPath(): String = memScoped {
            val path = allocArray<WCHARVar>(4096)
            check(GetModuleFileNameW(null, path, 4096u) > 0u) { "GetModuleFileNameW: ${GetLastError()}" }
            val testBinary = path.toKString()
            val binaries = testBinary.substringBeforeLast('\\').substringBeforeLast('\\')
            "$binaries\\shutdownChildDebugExecutable\\shutdownChild.exe"
        }
    }
}

private fun swallowEvent(event: DWORD): WINBOOL = if (event.toInt() == CTRL_C_EVENT) TRUE else FALSE
