# process

When someone presses Ctrl-C, runs `kill`, or closes the terminal, your program gets a shutdown request. This module
gives you one handler for all three in Kotlin Multiplatform. It runs on an ordinary thread. When it returns, the
process exits with the code a shell expects.

A signal handler is a hard place to run code. Almost nothing is safe to call in one, and each platform delivers
signals differently. This module takes the request out of the signal handler. It gives it to your code on a thread of
its own, the same way on every target that has signals.

**Targets:** JVM, Android, linuxX64, js, wasmJs and wasmWasi. A release also has linuxArm64, mingwX64, macosArm64, and
iOS, tvOS and watchOS with their simulators.

## Quick start

```kotlin
dependencies {
    implementation("com.fromwau.kern:process:$kernVersion")
}
```

This program counts until you press Ctrl-C, then says how far it got and exits 0:

```kotlin
import com.fromwau.kern.process.stopOnShutdownRequest
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.onError

fun main() {
    val stop = stopOnShutdownRequest(exitCode = 0)
        .onError { println("shutdown requests are not handled: $it") }
        .getOrNull() ?: return
    var rounds = 0L
    while (!stop.requested) rounds++
    println("${stop.request} after $rounds rounds")
}
```

The rest of the page covers the build setup, stopping a server or a worker loop, writes to a closed pipe, use in a
library, errors, platforms and testing. Detailed reference is on the [pages](#pages) linked at the end.

## Add to your build

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.frommhund.xyz/releases")
}

dependencies {
    implementation("com.fromwau.kern:process:$kernVersion")
}
```

- KMP consumers put it in `commonMain`.
- Everything is in the package `com.fromwau.kern.process`.
- Needs what [every kern module needs](../README.md#requirements).

## Stopping a server

A server already has a way to stop. You only need to call it when a request comes.

```kotlin
import com.fromwau.kern.process.onShutdownRequest
import com.fromwau.kern.result.onError

fun main() {
    val server = startServer()
    onShutdownRequest { server.stop() }
        .onError { println("shutdown requests are not handled: $it") }
    server.awaitTermination()
}
```

- The handler is a plain `(ShutdownRequest) -> Unit`, not a `suspend` function.
- It runs once, for the first request.
- It runs on a thread of its own.
- It gets which request it was.

When it returns, the process exits with the `exitCode` you passed. Without one, it ends as it would have without a
handler:

| request | `ShutdownRequest` | `exitCode` |
|---|---|---|
| Ctrl-C (`SIGINT`) | `Interrupt` | 130 |
| `kill` (`SIGTERM`) | `Terminate` | 143 |
| the terminal closes (`SIGHUP`) | `Hangup` | 129 |

- On Linux and macOS a native program, or one on Node, ends by the request's signal itself, so the program that
  started it sees a death by that signal. bash then stops a script loop on Ctrl-C, `xargs` stops, and Python's
  `subprocess` reports `-15` for `SIGTERM`. Most shells, bash and dash among them, show such a death as 128+N, the
  `exitCode` above.
- On the JVM and on Windows the process exits with the `exitCode` above, as the JVM does without a handler.
- The exit is the platform's normal one: shutdown hooks run on the JVM, `'exit'` listeners on Node, and natively
  `atexit` handlers registered after the call, then C stdio's buffered output is flushed.

**Your own exit code:** pass it as `exitCode`, as in `onShutdownRequest(exitCode = 0) { server.stop() }`.

- The process exits with it once the handler returns.
- Shutdown hooks and `atexit` handlers still run.
- It must be in 0..255. Anything else answers `ShutdownError.ExitCodeOutOfRange` and installs nothing.
- A systemd service counts exit 143 as a failure, so either pass `exitCode = 0` or set `SuccessExitStatus=143` in its
  unit (add 129 and 130 as needed).

**A code that depends on the cleanup:** return it from the handler of `exitOnShutdownRequest`:

```kotlin
exitOnShutdownRequest { if (server.saveSessions()) 0 else 3 }
    .onError { println("shutdown requests are not handled: $it") }
```

- Do not call `exit` or `exitProcess` in a handler for this: natively that can block forever.
- All else is as for `onShutdownRequest`, whose one install per process it shares.
- The code goes to the system as it is. Linux and macOS keep its low 8 bits, so 300 ends with 44.

**A handler that throws** does not stop the exit. kern does not catch the throw: it is reported as an uncaught
exception, to the thread's uncaught exception handler on the JVM, to your `setUnhandledExceptionHook` natively, or
printed to standard error without one. The process then ends as the request would without a handler, since a
code of yours is used only when the handler returns.

[While a request is handled](docs/while-a-request-is-handled.md) covers what can happen while your handler runs, and
[Requests that never reach your code](docs/requests-that-never-reach-your-code.md) what to check when a stop does
nothing.

## Stopping a worker loop

A loop that takes one job after another can stop itself between jobs. `stopOnShutdownRequest` installs no handler.
It records the first request. Your loop polls it and stops on its own:

```kotlin
import com.fromwau.kern.process.stopOnShutdownRequest
import com.fromwau.kern.result.getOrNull
import com.fromwau.kern.result.onError

fun main() {
    val stop = stopOnShutdownRequest()
        .onError { println("shutdown requests are not handled: $it") }
        .getOrNull()
    try {
        while (stop?.requested != true) processNextJob()
    } finally {
        deleteTempFiles()
    }
}
```

- Before a request, the process ends as usual.
- After a request, the process ends when `main` returns or anything exits. Any exit counts.
- It ends with the `exitCode` you passed. Without one, it ends as the request would without kern, as for a handler.
- `stop.request` says which request it was.
- It shares `onShutdownRequest`'s one install per process, its errors and its 0..255 rule.
- A second request ends the process at once, as for a handler.

**A crash counts as an exit too** on the JVM, so with `exitCode = 0` a cleanup that crashes exits 0. Leave `exitCode`
null if a crash must not look like success. Natively a throw escaping `main` ends the process as Kotlin/Native does, at
once.

[Stopping a worker loop](docs/worker-loops.md) has the details per platform, and the same loop stopped by a
handler on the JVM.

## Writes to a closed pipe

On Linux a write to a pipe or socket whose reader is gone ends the process by `SIGPIPE` before the write can fail,
and a write past the file size limit (`ulimit -f`) ends it by `SIGXFSZ`. `yourtool | head -1` then stops quietly,
which is usually right, but nothing runs after it: no `finally`, no temporary file removed, no last message.

`handleWriteSignals()` makes such a write fail instead, with `EPIPE` or `EFBIG`, which kern:terminal reports as
`WriteError.BrokenPipe` and `WriteError.Refused`. Once your cleanup is done, `endByBrokenPipe()` ends the process by
`SIGPIPE` after all, so the program that started yours sees what it sees from GNU tools:

```kotlin
import com.fromwau.kern.process.endByBrokenPipe
import com.fromwau.kern.process.handleWriteSignals
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.isSuccess
import com.fromwau.kern.result.onError
import com.fromwau.kern.terminal.BROKEN_PIPE_EXIT
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.terminal.defaultTerminal
import kotlin.system.exitProcess

fun main() {
    val terminal = defaultTerminal()
    handleWriteSignals().onError { terminal.err("a closed pipe still ends this program: $it\n") }
    printReport(terminal)
    terminal.afterWrites { written ->
        removeTemporaryFiles()
        if (written.errorOrNull() is WriteError.BrokenPipe) {
            endByBrokenPipe()
            exitProcess(BROKEN_PIPE_EXIT)
        }
        exitProcess(if (written.isSuccess()) 0 else 1)
    }
}
```

- Call `handleWriteSignals()` first thing in `main`. It changes the whole process, every thread and library in it.
- It gives each signal a handler that does nothing. A handler your program set stays.
- It replaces an ignore too, which your program usually inherited: Python's `os.system` starts programs with both
  signals ignored. Your program's own writes fail either way.
- Programs your program starts still get both signals at their default, so `yes` started from yours still stops quietly
  in `yes | head -1`. A handler is reset when a program starts; an ignore (`SIG_IGN`) would not be, which is why this is
  not `signal(SIGPIPE, SIG_IGN)`. kern:exec also resets both in the children it starts.
- **Kotlin/Native's `println` drops write errors.** Under this call a loop that only prints never learns its reader is
  gone, where `SIGPIPE` used to end it. Output past `ulimit -f` is lost while the program exits 0, where `SIGXFSZ` used
  to end it loudly. Write through kern:terminal, which reports both.
- On the JVM, `println` and `System.out` drop write errors as well. Check `System.out.checkError()`, or write through
  kern:terminal.
- A `kill -PIPE` from outside no longer ends the process either, so `timeout -s PIPE` stops working on it. It does
  interrupt a thread waiting in `poll`, `epoll_wait` or a sleep, which then returns early with `EINTR`.
- `endByBrokenPipe()` does not return on native Linux and Apple unless the system refuses, which answers
  `System(code)`, nor on Node on Linux and macOS. Once a shutdown request has arrived it exits instead, and ends as any
  exit does then: after an `onShutdownRequest` handler and as it decides, or as the stop decides. Called from
  that handler itself, it still raises `SIGPIPE`. Elsewhere it answers `Unsupported`, and the `exitProcess` after it
  ends the process with 141, the code a shell shows for `SIGPIPE`.
- The sample's `BrokenPipe` branch runs on native Linux and Apple, where kern:terminal can tell a closed pipe. The JVM
  reports it as `Unknown`, so the sample exits 1 there.

| platform | `handleWriteSignals()` | `endByBrokenPipe()` |
|---|---|---|
| native Linux and Apple | installs the handler: `Ok` | dies by `SIGPIPE` |
| Node on Linux and macOS | nothing to do, Node ignores both signals: `Ok` | dies by `SIGPIPE` |
| JVM | nothing to do, the JVM catches both signals itself: `Ok` | `Unsupported` |
| Android app | nothing to do, the runtime blocks `SIGPIPE`: `Ok` | `Unsupported` |

## Ending the process

`exit(code)` ends the process with `code`, as Rust's `std::process::exit` does. It never returns, so nothing after it
runs: no `finally` block, no other coroutine or thread. What the platform runs at exit still runs: the JVM's shutdown
hooks, and the C library's `atexit` handlers natively.

```kotlin
import com.fromwau.kern.process.exit
import com.fromwau.kern.result.Result
import com.fromwau.kern.terminal.defaultTerminal

fun main() {
    val terminal = defaultTerminal()
    terminal.out("done\n")
    terminal.afterWrites { written -> exit(if (written is Result.Success) 0 else 1) }
}
```

- The code goes to the system as it is. Linux and macOS keep its low 8 bits, so `exit(300)` ends with 44; Windows
  keeps all 32.
- Under Node, output still on its way to a pipe is lost when the process exits. `afterWrites` from
  [`kern:terminal`](../terminal/README.md) calls its block once Node has answered every write, so end from there, as
  above. Everywhere else a write has landed when it returns, and the block runs at once.
- WASI ends with `proc_exit`. A WASI runtime such as wasmtime ends the process with the code, and so does Node when its
  `WASI` is made with `returnOnExit: false`. The loader Kotlin generates for Node leaves that option out, and there the
  code is lost: Node ends with 0. Inside a `try` that catches `Throwable`, that `catch` receives the exit as an
  exception and the program runs on. A `suspend fun main` that calls a suspend function runs its whole body inside
  such a `catch`, so Node ends with 1 and an uncaught `WebAssembly.Exception`. Under Node, which kern's tests do not
  run WASI on, run the module with a loader of your own:

  ```js
  import { WASI } from 'node:wasi';
  import { argv, env } from 'node:process';
  import { readFileSync } from 'node:fs';

  const wasi = new WASI({ version: 'preview1', args: argv.slice(1), env, returnOnExit: false });
  const module = new WebAssembly.Module(readFileSync(new URL('./your-app.wasm', import.meta.url)));
  wasi.start(new WebAssembly.Instance(module, wasi.getImportObject()));
  ```
- A browser page has no process to end, so there `exit` throws `UnsupportedOperationException`, as Rust aborts on a
  target without a process.

## In a library

Leave the call to the application. A process has one handler, and the application picks the exit code. Expose a stop
function, or take a `ShutdownSource`, whose members are

```kotlin
fun onShutdownRequest(exitCode: Int? = null, handler: (ShutdownRequest) -> Unit): Result<Unit, ShutdownError>
fun exitOnShutdownRequest(handler: (ShutdownRequest) -> Int): Result<Unit, ShutdownError>
fun stopOnShutdownRequest(exitCode: Int? = null): Result<ShutdownStop, ShutdownError>
```

and call them without an `exitCode`. The application passes `systemShutdownSource()`, or wraps it to choose a code:

```kotlin
class WithExitCode(private val source: ShutdownSource, private val code: Int) : ShutdownSource {
    override fun onShutdownRequest(
        exitCode: Int?,
        handler: (ShutdownRequest) -> Unit,
    ): Result<Unit, ShutdownError> = source.onShutdownRequest(exitCode ?: code, handler)

    override fun exitOnShutdownRequest(handler: (ShutdownRequest) -> Int): Result<Unit, ShutdownError> =
        source.exitOnShutdownRequest(handler)

    override fun stopOnShutdownRequest(exitCode: Int?): Result<ShutdownStop, ShutdownError> =
        source.stopOnShutdownRequest(exitCode ?: code)
}

val server = LibraryServer(WithExitCode(systemShutdownSource(), code = 0))
```

A wrapper with a code outside 0..255 makes the library's install call answer `ShutdownError.ExitCodeOutOfRange`.

## Errors

`onShutdownRequest` and `exitOnShutdownRequest` return a `Result<Unit, ShutdownError>`. `stopOnShutdownRequest` returns
a `Result<ShutdownStop, ShutdownError>`. Installing is all or nothing: on an error nothing stays installed.

| `ShutdownError` | when |
|---|---|
| `AlreadyInstalled` | a handler or a stop is already installed in this process |
| `ExitCodeOutOfRange(exitCode)` | the `exitCode` you passed is outside 0..255 |
| `AlreadyShuttingDown` | the JVM is already shutting down |
| `Unsupported` | no requests reach this platform: an Android, iOS, tvOS or watchOS app |
| `Reserved(requests)` | the JVM keeps the requests in `requests` for itself |
| `OutOfResources` | the system ran out of file descriptors, threads or memory |
| `System(code)` | the system refused for another reason |

- For `AlreadyInstalled`, a call that failed does not count as installed.
- The JVM keeps all three requests for itself with `-Xrs`; on Windows, which has no `SIGHUP`, `Interrupt` and
  `Terminate`.
- The `code` of `System` is the system's `errno`.

```kotlin
import com.fromwau.kern.process.ShutdownError
import com.fromwau.kern.result.Result

when (val installed = onShutdownRequest { server.stop() }) {
    is Result.Success -> Unit
    is Result.Error -> when (val error = installed.error) {
        ShutdownError.AlreadyInstalled -> println("another part of the program already handles shutdown requests")
        is ShutdownError.ExitCodeOutOfRange -> println("exit code ${error.exitCode} is outside 0..255")
        ShutdownError.AlreadyShuttingDown -> println("the JVM is already shutting down")
        ShutdownError.Unsupported -> println("this platform sends no shutdown requests")
        is ShutdownError.MissingModule -> println("add ${error.module} to the JVM image")
        is ShutdownError.Reserved -> println("the JVM keeps ${error.requests} for itself")
        ShutdownError.OutOfResources -> println("out of resources")
        is ShutdownError.System -> println("the system refused: ${error.code}")
    }
}
```

Import kern's `Result`. Without it, `Result` is Kotlin's own and the `when` does not compile.

`handleWriteSignals()` and `endByBrokenPipe()` return a `Result<Unit, WriteSignalError>`:

| `WriteSignalError` | when |
|---|---|
| `Unsupported` | `endByBrokenPipe()` only: no process here can end by `SIGPIPE` |
| `System(code)` | the system refused, with its `errno`; `handleWriteSignals()` then changed nothing |

## Platforms

| platform | requests | how |
|---|---|---|
| native Linux and macOS | `SIGINT`, `SIGTERM`, `SIGHUP` | a C signal handler wakes a thread of the module's own |
| JVM on Linux and macOS | `SIGINT`, `SIGTERM`, `SIGHUP` | `sun.misc.Signal` |
| JVM on Windows | `SIGINT`, `SIGTERM` | the JVM there has no `SIGHUP`: a console closing, a logoff and a shutdown arrive as `Terminate`, and Ctrl-Break stays the JVM's thread dump |
| native Windows | Ctrl-C, Ctrl-Break, a console closing, a system shutdown | console control events; the shutdown is `Terminate`, as when `docker stop` ends a Windows container |
| Node | `SIGINT`, `SIGTERM`, `SIGHUP`, and `SIGBREAK` (Ctrl-Break) on Windows | Node's own signal events, on its event loop |
| Android, iOS, tvOS or watchOS app | none | `Unsupported` |

- On native Linux and macOS, the module's own thread runs your handler.
- On the JVM on Linux and macOS, your handler runs on a thread of its own.

**An Android, iOS, tvOS or watchOS app** is ended by the system with `SIGKILL`, which no handler sees, so there the
answer is `Unsupported`. Use the platform's app lifecycle instead. `handleWriteSignals()` does work in an Apple app,
where a write to a socket the other side closed would otherwise end the app.

## Testing

Code that takes a `ShutdownSource` can be tested with `FakeShutdownSource` from `kern:process-test`. It sends a
request to your handler on the test's thread without ending the process. See the
[process-test README](../process-test/README.md).

## Pages

- [Stopping a worker loop](docs/worker-loops.md): what a stop does on the JVM and on Linux, and a loop stopped by a
  handler on the JVM instead.
- [While a request is handled](docs/while-a-request-is-handled.md): a second request, a slow handler, `exitProcess`
  in the handler, and `main` returning while the handler runs.
- [Requests that never reach your code](docs/requests-that-never-reach-your-code.md): requests ignored at startup,
  and the signals that are not requests. Check it when a stop does nothing.

## License

[Apache-2.0](../LICENSE).
