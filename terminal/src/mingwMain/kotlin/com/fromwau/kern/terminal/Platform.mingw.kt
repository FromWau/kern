package com.fromwau.kern.terminal

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix._O_BINARY
import platform.posix._setmode
import platform.windows.CONSOLE_SCREEN_BUFFER_INFO
import platform.windows.CP_UTF8
import platform.windows.DWORD
import platform.windows.DWORDVar
import platform.windows.ENABLE_VIRTUAL_TERMINAL_PROCESSING
import platform.windows.ERROR_INVALID_HANDLE
import platform.windows.GetConsoleMode
import platform.windows.GetConsoleScreenBufferInfo
import platform.windows.GetLastError
import platform.windows.GetStdHandle
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.ReadConsoleW
import platform.windows.STD_ERROR_HANDLE
import platform.windows.STD_INPUT_HANDLE
import platform.windows.STD_OUTPUT_HANDLE
import platform.windows.SetConsoleMode
import platform.windows.SetConsoleOutputCP

// Both console steps must land before the first byte is written, so they run unconditionally here rather
// than inside a probe the color ladder can skip; only their answers are read later.
internal actual fun platformIo(): PlatformIo {
    val width = configureConsoleAndDetectWidth()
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
    )
}

/**
 * What is typed at the console, when standard input is one: the console hands it out in its input code page, which
 * is not UTF-8, and its UTF-8 input page loses every character past ASCII, so only its UTF-16 read gives the text.
 */
@OptIn(ExperimentalForeignApi::class)
private fun consoleInput(): WideInput? = memScoped {
    val handle = GetStdHandle(STD_INPUT_HANDLE)
    if (handle == null || handle == INVALID_HANDLE_VALUE) return@memScoped null
    if (GetConsoleMode(handle, alloc<DWORDVar>().ptr) == 0) return@memScoped null
    WideInput { chars -> readConsole(handle, chars) }
}

/** Reads what is typed into [chars]: how many, or why the console refused. */
@OptIn(ExperimentalForeignApi::class)
private fun readConsole(handle: HANDLE, chars: CharArray): Result<Int, ReadError> = memScoped {
    val read = alloc<DWORDVar>()
    val done = chars.usePinned { pinned ->
        ReadConsoleW(handle, pinned.addressOf(0), chars.size.convert(), read.ptr, null)
    }
    if (done == 0) {
        // A Windows error code, not an errno: only a closed handle has a cause of its own.
        val code = GetLastError().toInt()
        Err(if (code == ERROR_INVALID_HANDLE) ReadError.Unavailable else ReadError.Refused(SystemCause.Other, code))
    } else {
        Ok(read.value.toInt())
    }
}

// The UTF-8 opt-in rides along because it needs the attached-console handle this loop already finds;
// without it non-ASCII text is reinterpreted under the box's legacy code page and mojibaked on screen.
@OptIn(ExperimentalForeignApi::class)
private fun configureConsoleAndDetectWidth(): Int? = memScoped {
    val info = alloc<CONSOLE_SCREEN_BUFFER_INFO>()
    // A redirected/piped stdout fails the console query; try stderr too before giving up.
    for (stream in listOf(STD_OUTPUT_HANDLE, STD_ERROR_HANDLE)) {
        val handle = GetStdHandle(stream)
        if (handle != null && handle != INVALID_HANDLE_VALUE &&
            GetConsoleScreenBufferInfo(handle, info.ptr) != 0
        ) {
            SetConsoleOutputCP(CP_UTF8.convert())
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
