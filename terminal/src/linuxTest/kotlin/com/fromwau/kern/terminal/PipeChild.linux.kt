@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.toEscapedString
import com.fromwau.kern.result.getOrElse
import com.fromwau.kern.result.map
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import platform.posix.SIGPIPE
import platform.posix.SIG_DFL
import platform.posix.SIG_IGN
import platform.posix.close
import platform.posix.dup2
import platform.posix.pipe
import platform.posix.signal
import platform.posix.write

/**
 * The program [BrokenPipeLinuxTest] starts: sets SIGPIPE as `args[0]` says, puts a pipe whose reader is gone on
 * standard output, writes a line through [defaultTerminal] and reports its write result on standard error. With
 * `first line` it prints the first line of its standard input instead, and what was wrong with it; with `nul records`
 * each NUL-separated record of it, escaped; with `copy records` each NUL-separated record of it with its separator,
 * written back through `out(OsString)`; with `raw bytes` the bytes `caf`, 0xE9 and NUL, once through each of
 * `out(bytes)` and `out(OsString)`. With two arguments it is [stuckPipeChild].
 */
fun pipeChildMain(args: Array<String>) {
    if (args.size == 2) return stuckPipeChild(Stream.valueOf(args[0]), end = args[1])
    if (args.single() == "copy records") {
        val terminal = defaultTerminal()
        for (record in terminal.readInRecordsWithSeparator(separator = 0)) {
            terminal.out(record.getOrElse { return report("$it") })
        }
        return
    }
    if (args.single() == "raw bytes") {
        val terminal = defaultTerminal()
        terminal.out(RAW_BYTES)
        terminal.out(OsString.fromEncodedBytesOrNull(RAW_BYTES) ?: error("not a name here"))
        return
    }
    if (args.single() == "nul records") {
        val terminal = defaultTerminal()
        val records = terminal.readInRecords(separator = 0).map { record -> record.map { it.toEscapedString() } }
        terminal.out("${records.toList()}\n")
        return
    }
    if (args.single() == "first line") {
        val terminal = defaultTerminal()
        terminal.out("${terminal.readInLines().firstOrNull()}\n")
        return
    }
    if (args.single() == "first line then the rest") {
        val first = defaultTerminal().readInLines().firstOrNull()
        val rest = defaultTerminal().readIn().map { it.decodeToString() }
        defaultTerminal().out("$first $rest\n")
        return
    }
    // Set either way, so the test does not depend on how its runner started this process.
    signal(SIGPIPE, if (args.single() == "SIGPIPE default") SIG_DFL else SIG_IGN)
    memScoped {
        val ends = allocArray<IntVar>(2)
        check(pipe(ends) == 0) { "pipe failed" }
        close(ends[0])
        check(dup2(ends[1], 1) == 1) { "dup2 failed" }
        val _ = close(ends[1])
    }
    val terminal = defaultTerminal()
    terminal.out("line\n")
    report("${terminal.writeResult()}")
}

private fun report(line: String) {
    val bytes = "$line\n".encodeToByteArray()
    val _ = bytes.usePinned { write(2, it.addressOf(0), bytes.size.convert()) }
}

/** `caf`, then 0xE9, which is no UTF-8 on its own, then a NUL: the bytes `find -print0` writes for such a name. */
internal val RAW_BYTES = byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte(), 0)
