# Failed writes

How to end the process with the exit code, when the `afterWrites` block runs, which stream a failure names, what
each platform reports, and how to act after the reader closed the pipe.

Part of [`terminal`](../README.md). The snippets here call `exitCode` from its
[Failed writes](../README.md#failed-writes) section, which also says when to ask: once at the end for the exit
code, and [between steps](../README.md#stopping-between-steps) when more work follows a write.

## Ending the process

`exit` is yours, since ending the process is outside this module:

```kotlin
// commonMain
expect fun exit(code: Int): Nothing

// jvmMain, androidMain and nativeMain
actual fun exit(code: Int): Nothing = exitProcess(code)  // import kotlin.system.exitProcess

// jsMain and wasmJsMain, or webMain for both: under Node (import kotlin.js.ExperimentalWasmJsInterop)
actual fun exit(code: Int): Nothing {
    processExit(code)
    error("process.exit returned")
}

@OptIn(ExperimentalWasmJsInterop::class)
private fun processExit(code: Int): Unit = js("process.exit(code)")

// wasmWasiMain (import kotlin.wasm.ExperimentalWasmInterop and kotlin.wasm.WasmImport)
actual fun exit(code: Int): Nothing {
    procExit(code)
    error("proc_exit returned")
}

@OptIn(ExperimentalWasmInterop::class)
@WasmImport("wasi_snapshot_preview1", "proc_exit")
private external fun procExit(code: Int)
```

## When the block runs

`afterWrites` calls your block once, with `writeResult()`, after every write so far has landed or failed. It runs at
once. The exception is a call to `afterWrites` from inside another block, as
[Calling `afterWrites` from a block](#calling-afterwrites-from-a-block) describes.

Code that already suspends can ask `awaitWriteResult()` instead. It waits the same way:

```kotlin
suspend fun finish(terminal: Terminal): Int = exitCode(terminal, terminal.awaitWriteResult())
```

## Which stream failed

`writeResult()`, `afterWrites` and `awaitWriteResult()` report standard output's failure before standard error's.
Each error names its `stream`. A stream writes nothing after its first failure, and `writeResult()` keeps answering
that first failure.

To ask about one stream alone, call `writeResult(Stream.Out)` or `writeResult(Stream.Err)`. On `defaultTerminal()`
and `RecordingTerminal`, a failure on the other stream neither hides it nor stands in for it. A terminal of your own
that overrides only `writeResult()` reports at most the stream that one names.

## What each platform reports

| failure | Linux | JVM and Android |
|---|---|---|
| the reader closed the pipe | `SIGPIPE` ends the process | `Unknown` |
| a full disk | `Refused`, `NoSpace` | `Unknown` |
| a closed handle (`>&-`, `2>&-`) | `Refused`, `BadDescriptor` | `Unknown` |
| a full pipe someone made non-blocking | `Refused`, `WouldBlock`, after the bytes that fit | `Unknown` |

- **Linux.** A closed pipe ends the process with `SIGPIPE` first. It is `BrokenPipe` after kern:process's
  `handleWriteSignals()`. `Refused` says why as a `SystemCause`, read from the error number it keeps as `errno`.
- **A closed handle** is `BadDescriptor` only until the program opens a file: the system gives the next open the
  lowest free descriptor, so that file becomes standard output or error, and writes go into it with no error.
- **A write a signal interrupts** before any byte goes out, as a handler installed without `SA_RESTART` does, is
  written again, the rest of it included. kern reports no failure for it.
- **A non-blocking stdout.** On native, a process sharing the pipe, such as Node, can make it non-blocking. A write
  it cannot take yet is then `Refused(WouldBlock)`, as POSIX `write` reports it, and the bytes after the ones that
  fit are not written; kern does not wait, as neither Rust nor C's stdio does. Under Node the write waits for the
  reader instead, so every byte arrives and there is no `WouldBlock`. A WASI module under Node is not tested here.
- **wasmtime and a non-blocking stdout.** When the parent hands wasmtime a pipe it made non-blocking (`O_NONBLOCK`)
  and the reader falls behind until the pipe is full, wasmtime answers the write with `EIO`, so kern reports
  `Refused(InputOutput)` after the bytes that fit. kern does not wait on it: `EIO` is a real I/O error in POSIX, not a
  "try again", and wasmtime does not say how many bytes of the failed call it already wrote. The cause is in
  wasmtime (46.0.1 and 51.0.1 alike): its stdout stream gets `EAGAIN` from the host's `write`, and its table of
  system errors has no entry for `EAGAIN`, so the error falls through to `EIO`. A blocking pipe, the usual case,
  never meets it, and neither does a reader that keeps up.
- **wasmtime and a closed pipe.** A write after the reader closed the pipe is `EIO` too, so `yourtool | head -1`
  reports `Refused(InputOutput)` where native code gets `BrokenPipe`. wasmtime turns the host's `EPIPE` into a closed
  stream, and its preview1 layer answers every closed stream with `EIO`. kern leaves it `InputOutput`: the same `EIO`
  answers a full non-blocking pipe (above), so it cannot tell a reader that went from one that is slow.
- **JVM and Android.** `Unknown` carries the JDK's exception.

The JVM raises every failed write as the same exception, without the system's error code, so it cannot tell a
closed pipe from a full disk. `yourtool | head -1` reaches the `Unknown` branch there. That is why the README's
`exitCode` prints the failure and exits 1 rather than guessing.

On the JVM, `cause` is the `IOException` the JDK threw, for you to inspect or log; its message is in the system's
language. Elsewhere `cause` is null.

## Calling `afterWrites` from a block

- A call to `afterWrites` from inside a block does not run inside it. Its block runs once the running one returns.
- So a loop that writes and calls `afterWrites` again from its block keeps a flat stack however long it runs. That
  is how `outEach` works.
- This holds per thread, for every terminal. Inside a block, another terminal's `afterWrites` waits too.
- Waiting blocks run in the order they were added.
- If a block throws, the exception reaches the outermost `afterWrites` call. The blocks still waiting are dropped.

## Writing your last message after a closed pipe

On Linux a write to a closed pipe ends the process with `SIGPIPE` before `writeResult()` can answer. That
is usually what you want: `yourtool | head -1` stops quietly. kern:terminal does not change it.

When you still need to act after the pipe closes, for example to remove a temporary file or write a last message to
stderr, call [`kern:process`](../../process/README.md#writes-to-a-closed-pipe)'s `handleWriteSignals()` first thing in
`main`. Writes to the closed pipe then fail as `BrokenPipe`, and its `endByBrokenPipe()` ends the process by `SIGPIPE`
once you are done, as GNU tools end.

kern:process does not build for Apple's platforms yet. There, ignore the signal yourself; programs your program starts
then inherit the ignore, so a `yes` started from it prints an error in `yes | head -1` instead of stopping quietly:

```kotlin
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.signal

@OptIn(ExperimentalForeignApi::class)
fun ignoreBrokenPipes() {
    signal(SIGPIPE, SIG_IGN)
}
```

- Call it first thing in `main`, in `appleMain`.
- Writes to the closed pipe then fail as `BrokenPipe`.
