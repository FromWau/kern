package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.terminal.win32.kern_terminal_ReadConsoleW
import com.fromwau.kern.terminal.win32.kern_terminal_WriteConsoleW
import com.fromwau.kern.terminal.win32.kern_terminal_lastError
import kotlin.concurrent.Volatile
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.FILE
import platform.posix._O_BINARY
import platform.posix._setmode
import platform.posix.fflush
import platform.posix.fileno
import platform.posix.stderr
import platform.posix.stdout
import platform.windows.CONSOLE_SCREEN_BUFFER_INFO
import platform.windows.DWORD
import platform.windows.DWORDVar
import platform.windows.ENABLE_VIRTUAL_TERMINAL_PROCESSING
import platform.windows.ERROR_INVALID_HANDLE
import platform.windows.ERROR_OPERATION_ABORTED
import platform.windows.GetConsoleMode
import platform.windows.GetConsoleScreenBufferInfo
import platform.windows.GetStdHandle
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.STD_ERROR_HANDLE
import platform.windows.STD_INPUT_HANDLE
import platform.windows.STD_OUTPUT_HANDLE
import platform.windows.SetConsoleMode

// VT mode must land before the first byte is written, so it is set unconditionally here rather than inside a probe the
// color ladder can skip; only its answers are read later.
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformIo(): PlatformIo {
    val width = consoleWidth()
    val outVirtualTerminal = enableVirtualTerminal(STD_OUTPUT_HANDLE)
    val errVirtualTerminal = enableVirtualTerminal(STD_ERROR_HANDLE)
    return nativePlatformIo(
        width = { width },
        ansiCapable = { outVirtualTerminal },
        errAnsiCapable = { errVirtualTerminal },
        readInChunk = consoleInput()?.let { console -> console::read } ?: { buffer ->
            // Windows opens standard input in text mode, which turns CRLF into LF; binary mode passes the bytes as
            // written.
            _setmode(STDIN, _O_BINARY)
            readChunk(STDIN, buffer)
        },
        out = byteSink(GetStdHandle(STD_OUTPUT_HANDLE), binary(stdout), Stream.Out),
        err = byteSink(GetStdHandle(STD_ERROR_HANDLE), binary(stderr), Stream.Err),
    )
}

/**
 * [file] in binary mode: text mode would turn each `\n` into CRLF on its way to a pipe or file. Flushed first, as
 * `_setmode` asks of a stream already written to; a stream with no descriptor, as in a GUI process, is left alone,
 * since `_setmode` hands a bad one to the invalid-parameter handler.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun binary(file: CPointer<FILE>?): CPointer<FILE>? {
    val fd = fileno(file)
    if (fd >= 0) {
        fflush(file)
        _setmode(fd, _O_BINARY)
    }
    return file
}

/**
 * Where bytes for [handle] go: a console takes UTF-16 through `WriteConsoleW`, so no code page decides how it shows;
 * a pipe or file gets the bytes as they are through [file], as Microsoft's `WriteConsole` page and Rust's `std` both
 * choose by whether `GetConsoleMode` succeeds on the handle.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun byteSink(handle: HANDLE?, file: CPointer<FILE>?, stream: Stream): ByteSink =
    if (handle != null && isConsole(handle)) ConsoleSink(handle, stream) else StdioSink(file, stream)

@OptIn(ExperimentalForeignApi::class)
private fun isConsole(handle: HANDLE): Boolean = memScoped {
    handle != INVALID_HANDLE_VALUE && GetConsoleMode(handle, alloc<DWORDVar>().ptr) != 0
}

/**
 * A [ByteSink] writing to the console [console] as UTF-16: each write's bytes are read as UTF-8 on their own, each
 * part that is no UTF-8 as U+FFFD.
 */
@OptIn(ExperimentalForeignApi::class)
internal class ConsoleSink(
    private val console: HANDLE,
    private val stream: Stream,
) : ByteSink {
    @Volatile
    override var failure: WriteError? = null
        private set

    override fun write(bytes: ByteArray) {
        if (failure != null) return
        failure = writeWide(bytes.decodeUtf8(), stream, ::writeConsole)
    }

    private fun writeConsole(chars: CharArray, from: Int, count: Int): Result<Int, WriteError> = memScoped {
        val written = alloc<DWORDVar>()
        val done = chars.usePinned { pinned ->
            kern_terminal_WriteConsoleW(console, pinned.addressOf(from), count.convert(), written.ptr)
        }
        if (done != 0) Ok(written.value.toInt()) else Err(consoleWriteErrorOf(stream, kern_terminal_lastError()))
    }
}

/**
 * What is typed at the console, when standard input is one: the console hands it out in its input code page, which
 * is not UTF-8, and its UTF-8 input page loses every character past ASCII, so only its UTF-16 read gives the text.
 */
@OptIn(ExperimentalForeignApi::class)
private fun consoleInput(): WideInput? {
    val handle = GetStdHandle(STD_INPUT_HANDLE)
    if (handle == null || !isConsole(handle)) return null
    return WideInput { chars -> readConsole(handle, chars) }
}

/** Reads what is typed into [chars]: how many, or why the console refused. */
@OptIn(ExperimentalForeignApi::class)
private fun readConsole(handle: HANDLE, chars: CharArray): Result<Int, ReadError> {
    while (true) readConsoleOnce(handle, chars)?.let { return it }
}

@OptIn(ExperimentalForeignApi::class)
private fun readConsoleOnce(handle: HANDLE, chars: CharArray): Result<Int, ReadError>? = memScoped {
    val read = alloc<DWORDVar>()
    val done = chars.usePinned { pinned ->
        kern_terminal_ReadConsoleW(handle, pinned.addressOf(0), chars.size.convert(), read.ptr)
    }
    consoleRead(succeeded = done != 0, count = read.value.toInt(), lastError = kern_terminal_lastError())
}

/**
 * What one console read that [succeeded] with [count] characters and left [lastError] answers, or null when Ctrl-C or
 * Ctrl-Break cut it short: that read succeeds with no characters and `ERROR_OPERATION_ABORTED`, and is no end of input,
 * so it is read again, as Rust's `read_u16s` does.
 */
internal fun consoleRead(succeeded: Boolean, count: Int, lastError: UInt): Result<Int, ReadError>? = when {
    succeeded && count == 0 && lastError == ERROR_OPERATION_ABORTED.toUInt() -> null
    succeeded -> Ok(count)
    // A closed handle is no standard input, as EBADF says elsewhere.
    lastError == ERROR_INVALID_HANDLE.toUInt() -> Err(ReadError.Unavailable)
    else -> Err(ReadError.Refused(SystemCause.ofWindowsError(lastError), lastError.toInt()))
}

// A redirected stdout is no console; stderr may still be one.
@OptIn(ExperimentalForeignApi::class)
private fun consoleWidth(): Int? = memScoped {
    val info = alloc<CONSOLE_SCREEN_BUFFER_INFO>()
    for (stream in listOf(STD_OUTPUT_HANDLE, STD_ERROR_HANDLE)) {
        val handle = GetStdHandle(stream)
        if (handle != null && handle != INVALID_HANDLE_VALUE &&
            GetConsoleScreenBufferInfo(handle, info.ptr) != 0
        ) {
            val width = info.srWindow.Right - info.srWindow.Left + 1
            if (width > 0) return@memScoped width
        }
    }
    null
}

// The classic console host renders escape bytes literally until VT processing is opted into per handle, and a
// redirected handle is no console at all, so each standard handle answers for itself.
@OptIn(ExperimentalForeignApi::class)
private fun enableVirtualTerminal(stdHandle: DWORD): Boolean = memScoped {
    val handle = GetStdHandle(stdHandle)
    if (handle == null || handle == INVALID_HANDLE_VALUE) return@memScoped false
    val mode = alloc<DWORDVar>()
    if (GetConsoleMode(handle, mode.ptr) == 0) return@memScoped false
    val vtFlag: UInt = ENABLE_VIRTUAL_TERMINAL_PROCESSING.convert()
    if ((mode.value and vtFlag) != 0u) return@memScoped true
    SetConsoleMode(handle, mode.value or vtFlag) != 0
}
